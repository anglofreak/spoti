use crate::{
    config::*,
    limits::Used,
    policy::UaTier,
    server::{AppResult, Room, error, generate_id},
    wire::{self, pb},
};
use bytes::Bytes;
use parking_lot::Mutex;
use prost::Message;
use std::{
    collections::VecDeque,
    fmt,
    net::IpAddr,
    sync::{
        Arc, OnceLock, Weak,
        atomic::{AtomicI64, AtomicUsize, Ordering},
    },
    time::Instant,
};
use tokio::sync::Notify;

#[derive(Default)]
enum Affiliation {
    #[default]
    None,
    Pending(Weak<Room>),
    Member(Weak<Room>),
}
struct Identity {
    id: String,
    /// Whether a host has seen this ID.
    used: bool,
    username: String,
    picture: String,
    affiliation: Affiliation,
}

pub(crate) struct Capabilities {
    pub compression: bool,
    pub guest_only: bool,
    pub features: Vec<&'static str>,
}

#[derive(Default)]
struct Outbound {
    messages: VecDeque<Bytes>,
    queued_bytes: usize,
    pong: Option<(pb::PongPayload, u64)>,
    last_sync: Option<Instant>,
    closed: bool,
    close_frame: Option<(u16, &'static str)>,
}

pub(crate) enum Outgoing {
    Message(Bytes),
    /// The queue is drained and the connection must end, with a close frame if there is one.
    Close(Option<(u16, &'static str)>),
}

/// Bytes that wait to be read, counted together for everybody and for one neighbourhood.
#[derive(Clone, Debug, Default)]
pub struct Unread {
    pub all: Arc<AtomicUsize>,
    pub neighbourhood: Arc<AtomicUsize>,
}
impl Unread {
    fn add(&self, bytes: usize) {
        self.all.fetch_add(bytes, Ordering::Relaxed);
        self.neighbourhood.fetch_add(bytes, Ordering::Relaxed);
    }
    fn remove(&self, bytes: usize) {
        self.all.fetch_sub(bytes, Ordering::Relaxed);
        self.neighbourhood.fetch_sub(bytes, Ordering::Relaxed);
    }
    /// Whether somebody with `queued` bytes, `more` of them new, takes too much from the others.
    /// Those who hold the most are cut off first. Otherwise strangers who do not read could cut
    /// off a host who only has a lot to read after coming back.
    fn is_too_much(&self, queued: usize, more: usize) -> bool {
        let all = self.all.load(Ordering::Relaxed) + more;
        let neighbourhood = self.neighbourhood.load(Ordering::Relaxed) + more;
        (all > MAX_UNREAD_BYTES && neighbourhood > MAX_NEIGHBOURHOOD_UNREAD_BYTES)
            || (all > 2 * MAX_UNREAD_BYTES && queued > SHORT_SEND_QUEUE_BYTES)
    }
}

/// One WebSocket connection. Handlers queue messages here and never wait for the network.
pub struct Client {
    pub connection_id: u64,
    pub source: IpAddr,
    pub tier: UaTier,
    pub(crate) capabilities: OnceLock<Capabilities>,
    identity: Mutex<Identity>,
    outbound: Mutex<Outbound>,
    unread: Unread,
    guest_actions: Mutex<Used>,
    suggestions: Mutex<Used>,
    wake: Notify,
    /// Ends the connection without draining it. Only the connection task waits here.
    pub(crate) abort: Notify,
    /// Round trip of the latest WebSocket ping, or 0 before the first one.
    pub rtt_ms: AtomicI64,
}
impl fmt::Debug for Client {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_tuple("Client").field(&self.connection_id).finish()
    }
}
impl Client {
    pub fn new(
        connection_id: u64,
        id: String,
        source: IpAddr,
        tier: UaTier,
        unread: Unread,
    ) -> Arc<Self> {
        Arc::new(Self {
            connection_id,
            source,
            tier,
            capabilities: OnceLock::new(),
            identity: Mutex::new(Identity {
                id,
                used: false,
                username: String::new(),
                picture: String::new(),
                affiliation: Affiliation::None,
            }),
            outbound: Mutex::default(),
            unread,
            guest_actions: Mutex::default(),
            suggestions: Mutex::default(),
            wake: Notify::new(),
            abort: Notify::new(),
            rtt_ms: AtomicI64::new(0),
        })
    }

    pub fn id(&self) -> String {
        self.identity.lock().id.clone()
    }
    pub(crate) fn set_id(&self, id: String) {
        self.identity.lock().id = id;
    }
    pub fn username(&self) -> String {
        self.identity.lock().username.clone()
    }
    pub(crate) fn picture(&self) -> String {
        self.identity.lock().picture.clone()
    }
    pub fn room(&self) -> Option<Arc<Room>> {
        match &self.identity.lock().affiliation {
            Affiliation::Member(room) => room.upgrade(),
            _ => None,
        }
    }
    pub fn pending_room(&self) -> Option<Arc<Room>> {
        match &self.identity.lock().affiliation {
            Affiliation::Pending(room) => room.upgrade(),
            _ => None,
        }
    }
    pub(crate) fn require_unaffiliated(&self, in_room: &str, pending: &str) -> AppResult {
        if self.room().is_some() {
            Err(error("already_in_room", in_room))
        } else if self.pending_room().is_some() {
            Err(error("already_pending", pending))
        } else {
            Ok(())
        }
    }
    /// The ID for the next room. Every request to join gets one of its own, because the host's app
    /// does not ask twice about an ID that it knows, and two rooms should not tell that the same
    /// person was in both.
    pub(crate) fn fresh_id(&self) -> String {
        let mut identity = self.identity.lock();
        if std::mem::replace(&mut identity.used, true) {
            identity.id = generate_id("user");
        }
        identity.id.clone()
    }
    pub(crate) fn set_pending(&self, room: &Arc<Room>, username: String, picture: String) {
        let mut identity = self.identity.lock();
        identity.username = username;
        identity.picture = picture;
        identity.affiliation = Affiliation::Pending(Arc::downgrade(room));
    }
    pub(crate) fn set_member(&self, room: &Arc<Room>, id: &str, username: &str) {
        let mut identity = self.identity.lock();
        identity.id = id.into();
        identity.used = true;
        identity.username = username.into();
        identity.affiliation = Affiliation::Member(Arc::downgrade(room));
    }
    pub(crate) fn clear_affiliation(&self) {
        self.identity.lock().affiliation = Affiliation::None;
    }

    pub fn has_feature(&self, feature: &str) -> bool {
        self.capabilities
            .get()
            .is_some_and(|capabilities| capabilities.features.contains(&feature))
    }
    /// Clients that never negotiated predate capabilities and accept compression.
    fn compression(&self) -> bool {
        self.capabilities.get().is_none_or(|c| c.compression)
    }
    /// Whether this kind of client may lead a room. A television says that it does not want to.
    pub(crate) fn may_host(&self) -> bool {
        self.tier == UaTier::Allow && self.capabilities.get().is_none_or(|c| !c.guest_only)
    }
    /// Whether this connection is the host of a room at this moment.
    pub(crate) fn leads(self: &Arc<Self>) -> bool {
        self.room()
            .is_some_and(|room| room.inner.read().is_host(self))
    }
    pub(crate) fn count_guest_action(&self) -> AppResult {
        let used = self
            .guest_actions
            .lock()
            .count(GUEST_ACTIONS, Instant::now());
        used.map_err(|wait| error("rate_limited", "Too many actions").after(wait))
    }
    pub(crate) fn count_suggestion(&self) -> AppResult {
        let used = self.suggestions.lock().count(SUGGESTIONS, Instant::now());
        used.map_err(|wait| error("rate_limited", "Too many suggestions").after(wait))
    }
    /// Only for tests that need more than the limits allow.
    #[doc(hidden)]
    pub fn forget_limits(&self) {
        *self.guest_actions.lock() = Used::default();
        *self.suggestions.lock() = Used::default();
    }
    pub fn can_host(&self) -> bool {
        self.may_host() && !self.is_closed()
    }
    pub fn is_closed(&self) -> bool {
        self.outbound.lock().closed
    }

    /// Returns false when the connection is closed. A client that stops reading is disconnected
    /// rather than skipped, because it would miss state changes.
    pub fn enqueue(&self, message: Bytes) -> bool {
        let mut outbound = self.outbound.lock();
        if outbound.closed {
            return false;
        }
        let queued = outbound.queued_bytes + message.len();
        if outbound.messages.len() >= SEND_QUEUE_CAPACITY
            || queued > MAX_SEND_QUEUE_BYTES
            || self.unread.is_too_much(queued, message.len())
        {
            outbound.closed = true;
            self.discard(&mut outbound);
            self.abort.notify_one();
            return false;
        }
        outbound.queued_bytes = queued;
        self.unread.add(message.len());
        outbound.messages.push_back(message);
        self.wake.notify_one();
        true
    }
    /// Frees messages that nobody will read any more.
    fn discard(&self, outbound: &mut Outbound) {
        outbound.messages = VecDeque::new();
        self.unread
            .remove(std::mem::take(&mut outbound.queued_bytes));
    }
    /// Whether this client is far behind with reading.
    pub(crate) fn is_busy(&self) -> bool {
        self.outbound.lock().messages.len() >= HOST_BUSY_MESSAGES
    }
    pub fn send_payload(&self, kind: &str, payload: impl Into<Bytes>, request_id: u64) -> bool {
        self.enqueue(wire::encode_envelope(
            kind,
            payload,
            request_id,
            self.compression(),
        ))
    }
    pub fn send<M: Message>(&self, kind: &str, payload: &M, request_id: u64) -> bool {
        self.send_payload(kind, payload.encode_to_vec(), request_id)
    }
    /// Pongs overtake queued messages, and their send time is stamped when they leave.
    pub(crate) fn queue_pong(&self, pong: pb::PongPayload, request_id: u64) {
        self.outbound.lock().pong = Some((pong, request_id));
        self.wake.notify_one();
    }
    pub(crate) fn allow_sync_response(&self, now: Instant) -> bool {
        let mut outbound = self.outbound.lock();
        if outbound.closed
            || outbound
                .last_sync
                .is_some_and(|last| now.duration_since(last) < SYNC_RESPONSE_INTERVAL)
        {
            return false;
        }
        outbound.last_sync = Some(now);
        true
    }

    /// Delivers everything queued so far, then closes with this code.
    pub fn close(&self, code: u16, reason: &'static str) {
        let mut outbound = self.outbound.lock();
        if !outbound.closed {
            outbound.closed = true;
            outbound.close_frame = Some((code, reason));
        }
        self.wake.notify_one();
    }
    pub fn hard_close(&self) {
        self.outbound.lock().closed = true;
        self.abort.notify_one();
    }

    pub fn take_pong(&self, now_ms: i64) -> Option<Bytes> {
        let (mut pong, request_id) = self.outbound.lock().pong.take()?;
        pong.server_send_time = now_ms;
        Some(wire::encode_envelope(
            MSG_TYPE_PONG,
            pong.encode_to_vec(),
            request_id,
            false,
        ))
    }
    pub fn take_message(&self) -> Option<Bytes> {
        let mut outbound = self.outbound.lock();
        let message = outbound.messages.pop_front()?;
        outbound.queued_bytes -= message.len();
        self.unread.remove(message.len());
        Some(message)
    }
    pub(crate) async fn next_outgoing(&self, now_ms: impl Fn() -> i64) -> Outgoing {
        loop {
            if let Some(message) = self.take_pong(now_ms()).or_else(|| self.take_message()) {
                return Outgoing::Message(message);
            }
            {
                let outbound = self.outbound.lock();
                if outbound.closed && outbound.messages.is_empty() {
                    return Outgoing::Close(outbound.close_frame);
                }
            }
            self.wake.notified().await;
        }
    }
    /// For tests that need a client without a server.
    #[doc(hidden)]
    pub fn detached(connection_id: u64, source: IpAddr) -> Arc<Self> {
        let id = connection_id.to_string();
        Self::new(connection_id, id, source, UaTier::Allow, Unread::default())
    }
    pub(crate) fn record_rtt(&self, rtt_ms: i64) {
        self.rtt_ms.store(rtt_ms.max(1), Ordering::Relaxed);
    }
}

impl Drop for Client {
    fn drop(&mut self) {
        self.unread.remove(self.outbound.get_mut().queued_bytes);
    }
}

/// Encodes once for every group of clients that receives identical bytes.
pub(crate) fn broadcast_with<'a, B: Into<Bytes>>(
    clients: impl IntoIterator<Item = &'a Arc<Client>>,
    kind: &str,
    encode: impl Fn() -> B,
) {
    let mut variants = Vec::new();
    for client in clients {
        let variant = client.compression();
        let message = match variants.iter().find(|(key, _)| *key == variant) {
            Some((_, message)) => Bytes::clone(message),
            None => {
                let message = wire::encode_envelope(kind, encode(), 0, variant);
                variants.push((variant, message.clone()));
                message
            }
        };
        client.enqueue(message);
    }
}
pub fn broadcast<'a, M: Message>(
    clients: impl IntoIterator<Item = &'a Arc<Client>>,
    kind: &str,
    payload: &M,
) {
    broadcast_with(clients, kind, || payload.encode_to_vec());
}
