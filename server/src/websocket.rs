use crate::{
    client::{Client, Outgoing},
    config::*,
    limits::Spent,
    policy::UaTier,
    server::{Server, error, random, send_error},
};
use bytes::Bytes;
use futures_util::{Sink, SinkExt, StreamExt};
use std::{
    io,
    net::IpAddr,
    pin::Pin,
    sync::{
        Arc,
        atomic::{AtomicUsize, Ordering},
    },
    task::{Context, Poll, ready},
    time::Duration,
};
use tokio::{
    io::{AsyncRead, AsyncWrite, ReadBuf},
    time::{Instant, interval_at, sleep_until, timeout, timeout_at},
};
use tokio_tungstenite::{
    WebSocketStream,
    tungstenite::{
        Error, Message,
        protocol::{CloseFrame, Role, WebSocketConfig},
    },
};

/// How long the peer gets to answer a close frame before the connection drops.
const CLOSE_TIMEOUT: Duration = Duration::from_secs(1);

pub(crate) async fn serve<S: AsyncRead + AsyncWrite + Unpin>(
    server: &Arc<Server>,
    stream: S,
    source: IpAddr,
    user_agent: &str,
) {
    let client = server.new_client(source, user_agent);
    let unfinished = Arc::new(AtomicUsize::new(0));
    let stream = Measured {
        stream,
        client: client.clone(),
        unfinished: unfinished.clone(),
    };
    // The default buffers would cost 128 KiB per connection.
    let config = WebSocketConfig::default()
        .read_buffer_size(READ_BUFFER_SIZE)
        .write_buffer_size(4 * 1024)
        .max_message_size(Some(MAX_READ_MESSAGE_SIZE))
        .max_frame_size(Some(MAX_READ_MESSAGE_SIZE));
    let mut socket = WebSocketStream::from_raw_socket(stream, Role::Server, Some(config)).await;
    if client.tier == UaTier::Block {
        send_error(&client, &error("blocked_client", BLOCKED_CLIENT_MESSAGE), 0);
        client.close(1008, BLOCK_CLOSE_REASON);
    } else if !server.register(&client) {
        return;
    }
    tokio::select! {
        () = client.abort.notified() => {}
        // Errors only mean that the peer is gone or broke the protocol.
        _ = run(server, &client, &mut socket, &unfinished) => {}
    }
    server.remove_client(&client).await;
}

async fn run<S: AsyncRead + AsyncWrite + Unpin>(
    server: &Arc<Server>,
    client: &Arc<Client>,
    socket: &mut WebSocketStream<Measured<S>>,
    unfinished: &AtomicUsize,
) -> Result<(), Error> {
    let mut rate = RateWindow::default();
    let mut deadline = Instant::now() + READ_TIMEOUT;
    let ping_interval = server.config.ping_interval;
    let mut pings = interval_at(Instant::now() + ping_interval, ping_interval);
    // What the answer to the last ping must hold, and when the ping left.
    let mut asked = None;
    let mut resting = false;
    loop {
        // The random branch order keeps a steady stream of broadcasts from starving commands.
        tokio::select! {
            outgoing = client.next_outgoing(|| server.now_ms()) => match outgoing {
                Outgoing::Message(data) => write(socket, Message::Binary(data)).await?,
                Outgoing::Close(None) => return Ok(()),
                Outgoing::Close(Some((code, reason))) => {
                    let frame = CloseFrame { code: code.into(), reason: reason.into() };
                    write(socket, Message::Close(Some(frame))).await?;
                    // Unread input would turn the disconnect into a reset that can drop the frame.
                    let _ = timeout(CLOSE_TIMEOUT, async {
                        while let Some(Ok(_)) = socket.next().await {}
                    }).await;
                    return Ok(());
                }
            },
            _ = pings.tick() => {
                let nonce = Bytes::copy_from_slice(&random::<8>());
                asked = Some((nonce.clone(), server.now_ms()));
                write(socket, Message::Ping(nonce)).await?;
            }
            () = sleep_until(rate.start + MESSAGE_RATE_WINDOW), if resting => resting = false,
            incoming = timeout_at(deadline, socket.next()), if !resting => {
                let received_at = server.now_ms();
                let Ok(Some(message)) = incoming else {
                    return Ok(());
                };
                deadline = Instant::now() + READ_TIMEOUT;
                let message = message?;
                match &message {
                    // A control frame may come in the middle of a message and does not end it.
                    Message::Ping(data) | Message::Pong(data) => {
                        let frame = CONTROL_FRAME_OVERHEAD + data.len();
                        let _ = unfinished.try_update(Ordering::Relaxed, Ordering::Relaxed, |n| {
                            Some(n.saturating_sub(frame))
                        });
                    }
                    _ => unfinished.store(0, Ordering::Relaxed),
                }
                // Whoever sends much more than is allowed is not even read until the second is
                // over, because reading and dropping it would cost everybody else the processor.
                resting = rate.is_flood(message.len());
                match message {
                    // Blocked, displaced or restarting clients no longer get to change anything.
                    Message::Binary(_) if client.is_closed() => {}
                    Message::Binary(data) => match rate.admit(data.len()) {
                        Admission::Accept => server.handle_message(client, data, received_at).await,
                        Admission::Warn => {
                            let failure = error("rate_limited", "Too many messages");
                            send_error(client, &failure.after(MESSAGE_RATE_WINDOW), 0);
                        }
                        Admission::Drop => {}
                    },
                    // A pong that nobody asked for would make its sender look close, and the
                    // closest person leads when the host is away.
                    Message::Pong(data) => {
                        if let Some((_, sent_at)) = asked.take_if(|(nonce, _)| *nonce == data) {
                            client.record_rtt(received_at - sent_at);
                        }
                    }
                    Message::Close(_) => {
                        // Tungstenite has queued the reply.
                        let _ = timeout(CLOSE_TIMEOUT, socket.flush()).await;
                        return Ok(());
                    }
                    // Metrolist only sends binary messages. Tungstenite answers pings itself.
                    _ => {}
                }
                // Everybody else has a turn after each message. Otherwise a thousand connections
                // that never stop sending would let the others wait for seconds.
                tokio::task::yield_now().await;
            }
        }
    }
}

async fn write(
    socket: &mut (impl Sink<Message, Error = Error> + Unpin),
    message: Message,
) -> Result<(), Error> {
    timeout(WRITE_TIMEOUT, socket.send(message))
        .await
        .unwrap_or(Err(Error::ConnectionClosed))
}

/// Header and mask of a control frame from a client.
const CONTROL_FRAME_OVERHEAD: usize = 6;

/// Ends a connection whose unfinished message grows beyond what this client may send. The limit of
/// the WebSocket library is the same for everybody and would let every stranger hold the memory of
/// a whole queue.
struct Measured<S> {
    stream: S,
    client: Arc<Client>,
    /// Bytes since the last finished message.
    unfinished: Arc<AtomicUsize>,
}
impl<S: AsyncRead + Unpin> AsyncRead for Measured<S> {
    fn poll_read(
        self: Pin<&mut Self>,
        context: &mut Context<'_>,
        buffer: &mut ReadBuf<'_>,
    ) -> Poll<io::Result<()>> {
        let this = self.get_mut();
        let before = buffer.filled().len();
        ready!(Pin::new(&mut this.stream).poll_read(context, buffer))?;
        let read = buffer.filled().len() - before;
        let unfinished = this.unfinished.fetch_add(read, Ordering::Relaxed) + read;
        // The last read can already hold the beginning of the next message.
        if unfinished > MAX_GUEST_MESSAGE_SIZE + READ_BUFFER_SIZE
            && (unfinished > 2 * MAX_READ_MESSAGE_SIZE || !this.client.leads())
        {
            return Poll::Ready(Err(io::ErrorKind::InvalidData.into()));
        }
        Poll::Ready(Ok(()))
    }
}
impl<S: AsyncWrite + Unpin> AsyncWrite for Measured<S> {
    fn poll_write(
        self: Pin<&mut Self>,
        context: &mut Context<'_>,
        buffer: &[u8],
    ) -> Poll<io::Result<usize>> {
        Pin::new(&mut self.get_mut().stream).poll_write(context, buffer)
    }
    fn poll_flush(self: Pin<&mut Self>, context: &mut Context<'_>) -> Poll<io::Result<()>> {
        Pin::new(&mut self.get_mut().stream).poll_flush(context)
    }
    fn poll_shutdown(self: Pin<&mut Self>, context: &mut Context<'_>) -> Poll<io::Result<()>> {
        Pin::new(&mut self.get_mut().stream).poll_shutdown(context)
    }
}

enum Admission {
    Accept,
    /// The first message over a limit in this second.
    Warn,
    Drop,
}
/// Messages in the current second, and bytes in the long run.
struct RateWindow {
    start: Instant,
    count: usize,
    refused: bool,
    /// Everything in this second, also pings, pongs, texts and what was dropped.
    frames: usize,
    frame_bytes: usize,
    spent: Spent,
}
impl Default for RateWindow {
    fn default() -> Self {
        Self {
            start: Instant::now(),
            count: 0,
            refused: false,
            frames: 0,
            frame_bytes: 0,
            spent: Spent::default(),
        }
    }
}
impl RateWindow {
    /// Counts whatever has arrived, and says whether it is far beyond what an app ever sends.
    fn is_flood(&mut self, bytes: usize) -> bool {
        if self.start.elapsed() >= MESSAGE_RATE_WINDOW {
            *self = Self {
                spent: self.spent,
                ..Self::default()
            };
        }
        self.frames += 1;
        self.frame_bytes += bytes;
        self.frames >= MAX_FRAMES_PER_WINDOW || self.frame_bytes >= MAX_FRAME_BYTES_PER_WINDOW
    }
    fn admit(&mut self, bytes: usize) -> Admission {
        self.count += 1;
        if self.count <= MAX_MESSAGES_PER_WINDOW
            && self.spent.has(bytes, MESSAGE_BYTES, Instant::now().into())
        {
            self.spent.add(bytes);
            return Admission::Accept;
        }
        if std::mem::replace(&mut self.refused, true) {
            Admission::Drop
        } else {
            Admission::Warn
        }
    }
}
