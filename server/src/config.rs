use crate::limits::{Allowance, Limit};
use ipnet::IpNet;
use std::{
    env, fmt,
    net::{IpAddr, Ipv6Addr, SocketAddr},
    path::PathBuf,
    time::Duration,
};

pub const RECONNECT_GRACE_PERIOD: Duration = Duration::from_secs(900);
pub const HOST_FAILOVER_TIMEOUT: Duration = Duration::from_secs(30);
/// How often rooms are checked for expired sessions and absent hosts.
pub const ROOM_SWEEP_INTERVAL: Duration = Duration::from_secs(5);
/// A room in which nobody does anything for this long ends.
pub const ROOM_IDLE_TIMEOUT: Duration = Duration::from_secs(12 * 3600);
/// How long a connection may take to say what it wants, and how long it may stay idle before that.
pub const HEADER_TIMEOUT: Duration = Duration::from_secs(10);
pub const READ_TIMEOUT: Duration = Duration::from_secs(60);
pub const WRITE_TIMEOUT: Duration = Duration::from_secs(10);
pub const PING_INTERVAL: Duration = Duration::from_secs(30);
pub const RESTART_ETA: Duration = Duration::from_secs(5);
/// Rooms in one transaction. Until it ends the database keeps the old and the new version, so that
/// saving all rooms at once would need the memory of all of them again.
pub const ROOMS_PER_SAVE: usize = 32;
pub const STATE_FLUSH_INTERVAL: Duration = Duration::from_secs(2);
pub const SYNC_RESPONSE_INTERVAL: Duration = Duration::from_secs(5);
/// Refreshes the saved flush time of an idle server, so a restart can tell how long it was down.
pub const FLUSH_HEARTBEAT: Duration = Duration::from_secs(30);
pub const MAX_ACTION_TRANSIT_COMPENSATION: Duration = Duration::from_secs(30);
pub const HTTP_SHUTDOWN_TIMEOUT: Duration = Duration::from_secs(2);
pub const CLIENT_DRAIN_TIMEOUT: Duration = Duration::from_secs(8);
pub const FORCED_DISCONNECT_TIMEOUT: Duration = Duration::from_secs(1);
pub const MAX_USERNAME_CHARS: usize = 30;
pub const MAX_USERNAME_LENGTH: usize = 4 * MAX_USERNAME_CHARS;
pub const MAX_ROOM_CODE_LENGTH: usize = 10;
pub const MAX_TRACK_ID_LENGTH: usize = 200;
pub const MAX_TRACK_TITLE_LENGTH: usize = 200;
pub const MAX_TRACK_ARTIST_LENGTH: usize = 200;
pub const MAX_USER_ID_LENGTH: usize = 40;
pub const MAX_QUEUE_SIZE: usize = 1000;
pub const MAX_QUEUE_INPUT_SIZE: usize = 2000;
pub const MAX_PENDING_JOINS: usize = 100;
pub const MAX_PENDING_SUGGESTIONS: usize = 100;
pub const MAX_SUGGESTIONS_PER_USER: usize = 10;
pub const MAX_QUEUE_BYTES: usize = 100 * 1024;
pub const MAX_CLIENTS: usize = 1_500;
/// Connections that have not become a WebSocket.
pub const MAX_HTTP_CONNECTIONS: usize = 500;
pub const MAX_ROOMS: usize = 300;
pub const MAX_CLIENTS_PER_ROOM: usize = 100;
pub const MAX_CONNECTIONS_PER_SOURCE: usize = 32;
pub const MAX_ROOMS_PER_SOURCE: usize = 20;
/// When the server is full, a neighbourhood with more than this gives something up for a newcomer
/// who has less. Below it, nobody has to.
pub const FAIR_CONNECTIONS: usize = 8;
pub const FAIR_ROOMS: usize = 2;
/// Connections beyond the limit while others are being closed for them.
pub const DISPLACED_CLIENTS: usize = 50;
/// When the server is full, a room in which somebody has waited alone and done nothing for this
/// long gives way.
pub const LONELY_ROOM_TIMEOUT: Duration = Duration::from_secs(600);
/// How long the health check waits for the lock that everything needs.
pub const HEALTH_LOCK_TIMEOUT: Duration = Duration::from_secs(1);
/// Addresses that each limit remembers.
pub const MAX_REMEMBERED_SOURCES: usize = 3_000;
/// Addresses of removed people that a room remembers.
pub const MAX_REMOVED_SOURCES: usize = 100;
pub(crate) const ROOM_CREATES: Limit = Limit {
    times: 10,
    window: Duration::from_secs(60),
};
pub(crate) const WRONG_CODES: Limit = Limit {
    times: 10,
    window: Duration::from_secs(600),
};
pub(crate) const JOIN_REQUESTS: Limit = Limit {
    times: 40,
    window: Duration::from_secs(60),
};
pub(crate) const RECONNECTS: Limit = Limit {
    times: 20,
    window: Duration::from_secs(60),
};
pub(crate) const GUEST_ACTIONS: Limit = Limit {
    times: 10,
    window: Duration::from_secs(5),
};
pub(crate) const SUGGESTIONS: Limit = Limit {
    times: 60,
    window: Duration::from_secs(60),
};
/// A whole queue fits. Only a host needs that much.
pub const MAX_READ_MESSAGE_SIZE: usize = 128 * 1024;
pub const MAX_GUEST_MESSAGE_SIZE: usize = 16 * 1024;
pub const READ_BUFFER_SIZE: usize = 4 * 1024;
pub const MAX_HEADER_BYTES: usize = 16 * 1024;
pub const MESSAGE_RATE_WINDOW: Duration = Duration::from_secs(1);
pub const MAX_MESSAGES_PER_WINDOW: usize = 60;
pub const MAX_ENVELOPE_TYPE_LENGTH: usize = 64;
/// Everything that arrives on a connection in one second, before it is not read for a while.
pub const MAX_FRAMES_PER_WINDOW: usize = 10 * MAX_MESSAGES_PER_WINDOW;
pub const MAX_FRAME_BYTES_PER_WINDOW: usize = 1024 * 1024;
/// What a connection may send.
pub(crate) const MESSAGE_BYTES: Allowance = Allowance {
    at_once: 512 * 1024,
    per_second: 64 * 1024,
};
/// How much queue a room may send to each of its people. A message of a few bytes, such as
/// `queue_remove`, sends the whole queue to everybody.
pub(crate) const QUEUE_BYTES: Allowance = Allowance {
    at_once: 2 * 1024 * 1024,
    per_second: 64 * 1024,
};
pub const MAX_DECODED_PAYLOAD_SIZE: usize = 256 * 1024;
pub const MAX_GUEST_PAYLOAD_SIZE: usize = 32 * 1024;
pub const MAX_CLIENT_FEATURES: usize = 32;
/// Sound goes in pieces of this size, only the last one is shorter. The apps count with it too.
pub const SOUND_PIECE_BYTES: usize = 256 * 1024;
/// A song of five minutes without loss needs about 35 MB.
pub const MAX_SOUND_BYTES: usize = 80 * 1024 * 1024;
/// The song that plays, the next one, and the last one for those who are a little behind.
pub const MAX_SOUNDS_PER_ROOM: usize = 3;
/// Memory for the sound of all rooms. Without room for one, its guests use their own sources.
pub const SOUND_MEMORY: usize = 320 * 1024 * 1024;
pub const SOUND_WAIT: Duration = Duration::from_secs(20);
pub const SOUND_LOOK_INTERVAL: Duration = Duration::from_secs(2);
pub const SOUND_UPLOAD_TIMEOUT: Duration = Duration::from_secs(60);
pub const MAX_WAITING_FOR_SOUND: usize = 300;
/// What all guests together may fetch, so that the connection of the server stays free for the
/// messages. New songs are refused long before the ones that play are.
pub(crate) const SOUND_BYTES: Allowance = Allowance {
    at_once: 256 * 1024 * 1024,
    per_second: 4 * 1024 * 1024,
};
pub(crate) const SOUND_OFFERS: Allowance = Allowance {
    at_once: 96 * 1024 * 1024,
    ..SOUND_BYTES
};
pub const SEND_QUEUE_CAPACITY: usize = 512;
/// With this many unread messages the host gets no more requests of guests and strangers, so that
/// they cannot push the host out.
pub const HOST_BUSY_MESSAGES: usize = SEND_QUEUE_CAPACITY / 2;
/// When it is worth asking again after too many people wait in front of a room.
pub const PENDING_RETRY: Duration = Duration::from_secs(10);
pub const HOST_BUSY_RETRY: Duration = Duration::from_secs(2);
pub const MAX_SEND_QUEUE_BYTES: usize = 1024 * 1024;
/// Unread bytes of all clients together. Beyond it, one neighbourhood may only have the share
/// below, and beyond twice as much only short queues are left for anybody.
pub const MAX_UNREAD_BYTES: usize = 16 * 1024 * 1024;
pub const MAX_NEIGHBOURHOOD_UNREAD_BYTES: usize = 1024 * 1024;
pub const SHORT_SEND_QUEUE_BYTES: usize = 128 * 1024;
pub const COMPRESSION_THRESHOLD: usize = 100;
pub const ROOM_CODE_LENGTH: usize = 8;
pub const SESSION_TOKEN_BYTES: usize = 32;
pub const MAX_TRACK_DURATION: i64 = 86_400_000;
pub const UNKNOWN_RTT_MS: i64 = 3_600_000;
pub const MAX_DRIFT_SAMPLE_AGE_MS: i64 = 10_000;
pub const SERVER_VERSION: &str = "2";
pub const ROOM_CODE_ALPHABET: &[u8] = b"1234567890QWERTYUPASDFGHJLKZXCVBNM";
pub const BLOCKED_CLIENT_MESSAGE: &str = "This client is not permitted on this server";
pub const DEFAULT_JOIN_REJECTION: &str = "Join request rejected by host";
pub const DEFAULT_KICK_REASON: &str = "You have been kicked from the room";
pub const ROOM_CLOSED_REASON: &str = "Room closed: nobody left can host it";
pub const ROOM_UNAVAILABLE_REASON: &str = "Room is no longer available";
pub const SERVER_RESTARTING_MESSAGE: &str = "Server restarting";
pub const RESTART_CLOSE_REASON: &str = "server restarting";
pub const BLOCK_CLOSE_REASON: &str = "blocked client";
pub const TOO_OLD_CLOSE_REASON: &str = "client too old";
pub const REPLACED_CLOSE_CODE: u16 = 4001;
pub const REPLACED_CLOSE_REASON: &str = "replaced";
pub const ROOM_ENDED_REASON: &str = "The host has ended the room";
// Why somebody is no longer in a room, for the app to choose its own words.
pub const CODE_DECLINED: &str = "declined";
pub const CODE_REMOVED: &str = "removed";
pub const CODE_ENDED: &str = "ended";
pub const CODE_CLOSED: &str = "closed";
/// Pages that may connect besides one on this host: Spotify's desktop client.
pub const ALLOWED_ORIGINS: [&str; 1] = ["https://xpui.app.spotify.com"];

// Metrolist mirrors these names in MessageTypes, ProtocolFeatures and PlaybackActions.
pub const MSG_TYPE_CREATE_ROOM: &str = "create_room";
pub const MSG_TYPE_JOIN_ROOM: &str = "join_room";
pub const MSG_TYPE_LEAVE_ROOM: &str = "leave_room";
pub const MSG_TYPE_APPROVE_JOIN: &str = "approve_join";
pub const MSG_TYPE_REJECT_JOIN: &str = "reject_join";
pub const MSG_TYPE_PLAYBACK_ACTION: &str = "playback_action";
pub const MSG_TYPE_BUFFER_READY: &str = "buffer_ready";
pub const MSG_TYPE_KICK_USER: &str = "kick_user";
pub const MSG_TYPE_TRANSFER_HOST: &str = "transfer_host";
pub const MSG_TYPE_PING: &str = "ping";
pub const MSG_TYPE_REQUEST_SYNC: &str = "request_sync";
pub const MSG_TYPE_RECONNECT: &str = "reconnect";
pub const MSG_TYPE_SUGGEST_TRACK: &str = "suggest_track";
pub const MSG_TYPE_APPROVE_SUGGESTION: &str = "approve_suggestion";
pub const MSG_TYPE_REJECT_SUGGESTION: &str = "reject_suggestion";
pub const MSG_TYPE_CLIENT_CAPABILITIES: &str = "client_capabilities";
pub const MSG_TYPE_ROOM_CREATED: &str = "room_created";
pub const MSG_TYPE_JOIN_REQUEST: &str = "join_request";
pub const MSG_TYPE_JOIN_APPROVED: &str = "join_approved";
pub const MSG_TYPE_JOIN_REJECTED: &str = "join_rejected";
pub const MSG_TYPE_USER_JOINED: &str = "user_joined";
pub const MSG_TYPE_USER_LEFT: &str = "user_left";
pub const MSG_TYPE_SYNC_PLAYBACK: &str = "sync_playback";
pub const MSG_TYPE_BUFFER_COMPLETE: &str = "buffer_complete";
pub const MSG_TYPE_ERROR: &str = "error";
pub const MSG_TYPE_PONG: &str = "pong";
pub const MSG_TYPE_HOST_CHANGED: &str = "host_changed";
pub const MSG_TYPE_KICKED: &str = "kicked";
pub const MSG_TYPE_SYNC_STATE: &str = "sync_state";
pub const MSG_TYPE_RECONNECTED: &str = "reconnected";
pub const MSG_TYPE_USER_RECONNECTED: &str = "user_reconnected";
pub const MSG_TYPE_USER_DISCONNECTED: &str = "user_disconnected";
pub const MSG_TYPE_SUGGESTION_RECEIVED: &str = "suggestion_received";
pub const MSG_TYPE_SUGGESTION_APPROVED: &str = "suggestion_approved";
pub const MSG_TYPE_SUGGESTION_REJECTED: &str = "suggestion_rejected";
pub const MSG_TYPE_SERVER_CAPABILITIES: &str = "server_capabilities";
pub const MSG_TYPE_ACK: &str = "ack";
pub const MSG_TYPE_SERVER_RESTARTING: &str = "server_restarting";
pub const MSG_TYPE_SUGGESTION_SUBMITTED: &str = "suggestion_submitted";
pub const MSG_TYPE_ROOM_SETTINGS: &str = "room_settings";
pub const MSG_TYPE_GUEST_ACTION: &str = "guest_action";
pub const MSG_TYPE_PREVIEW_ROOM: &str = "preview_room";
pub const MSG_TYPE_ROOM_PREVIEW: &str = "room_preview";
pub const MSG_TYPE_OFFER_SOUND: &str = "offer_sound";
pub const MSG_TYPE_SOUND_OFFERED: &str = "sound_offered";
pub const MSG_TYPE_SOUNDS: &str = "sounds";
pub const FEATURE_REQUEST_ID: &str = "request_id";
pub const FEATURE_ORIGIN_TAG: &str = "origin_tag";
pub const FEATURE_DRIFT_REPORT: &str = "drift_report";
pub const FEATURE_DESYNC_CANARY: &str = "desync_canary";
pub const FEATURE_SERVER_RESTARTING: &str = "server_restarting";
pub const FEATURE_SUGGESTION_ACK: &str = "suggestion_ack";
pub const FEATURE_REPLACE_QUEUE: &str = "replace_queue";
pub const FEATURE_HOST_SEQUENCE: &str = "host_sequence";
pub const FEATURE_TRACK_REVISION: &str = "track_revision";
pub const FEATURE_UPDATE_TRACK: &str = "update_track";
pub const FEATURE_GUEST_ACTIONS: &str = "guest_actions";
pub const FEATURE_ROOM_SETTINGS: &str = "room_settings";
pub const FEATURE_END_ROOM: &str = "end_room";
pub const FEATURE_SOUND: &str = "sound";
pub const FEATURE_ROOM_PREVIEW: &str = "room_preview";
pub const ACTION_PLAY: &str = "play";
pub const ACTION_PAUSE: &str = "pause";
pub const ACTION_SEEK: &str = "seek";
pub const ACTION_NEXT: &str = "next";
pub const ACTION_PREVIOUS: &str = "previous";
pub const ACTION_MOVE: &str = "move";
pub const ACTION_REMOVE: &str = "remove";
pub const ACTION_SKIP_NEXT: &str = "skip_next";
pub const ACTION_SKIP_PREV: &str = "skip_prev";
pub const ACTION_CHANGE_TRACK: &str = "change_track";
pub const ACTION_QUEUE_ADD: &str = "queue_add";
pub const ACTION_QUEUE_REMOVE: &str = "queue_remove";
pub const ACTION_QUEUE_CLEAR: &str = "queue_clear";
pub const ACTION_SYNC_QUEUE: &str = "sync_queue";
pub const ACTION_SET_VOLUME: &str = "set_volume";
pub const ACTION_UPDATE_TRACK: &str = "update_track";
pub const SERVER_FEATURES: [&str; 15] = [
    FEATURE_REQUEST_ID,
    FEATURE_ORIGIN_TAG,
    FEATURE_DRIFT_REPORT,
    FEATURE_DESYNC_CANARY,
    FEATURE_SERVER_RESTARTING,
    FEATURE_SUGGESTION_ACK,
    FEATURE_REPLACE_QUEUE,
    FEATURE_HOST_SEQUENCE,
    FEATURE_TRACK_REVISION,
    FEATURE_UPDATE_TRACK,
    FEATURE_GUEST_ACTIONS,
    FEATURE_ROOM_SETTINGS,
    FEATURE_END_ROOM,
    FEATURE_SOUND,
    FEATURE_ROOM_PREVIEW,
];

#[derive(Clone, Debug)]
pub struct Config {
    pub port: u16,
    pub database_file: PathBuf,
    pub trusted_proxies: Vec<IpNet>,
    /// Empty when no policy file is configured.
    pub ua_policy_file: PathBuf,
    /// The oldest version of the protocol that is served. 0 also serves clients without a version.
    pub min_protocol: i32,
    /// Bytes for the sound of all rooms. 0 switches the feature off.
    pub sound_memory: usize,
    pub header_timeout: Duration,
    pub ping_interval: Duration,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ConfigError(pub String);

impl fmt::Display for ConfigError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(&self.0)
    }
}
impl std::error::Error for ConfigError {}

impl Config {
    pub fn from_env() -> Result<Self, ConfigError> {
        Self::from_lookup(|name| env::var(name).ok())
    }

    pub fn from_lookup(lookup: impl Fn(&str) -> Option<String>) -> Result<Self, ConfigError> {
        let non_empty = |name: &str| lookup(name).filter(|value| !value.is_empty());
        Ok(Self {
            port: match non_empty("PORT") {
                Some(port) => port
                    .parse()
                    .map_err(|e| ConfigError(format!("invalid PORT {port:?}: {e}")))?,
                None => 8080,
            },
            database_file: non_empty("DATABASE_FILE")
                .unwrap_or_else(|| "metroserver.db".into())
                .into(),
            // An explicitly empty list trusts nobody.
            trusted_proxies: parse_trusted_proxies(
                lookup("TRUSTED_PROXY_CIDRS")
                    .as_deref()
                    .unwrap_or("127.0.0.0/8,::1/128"),
            )?,
            ua_policy_file: lookup("UA_POLICY_FILE").unwrap_or_default().into(),
            min_protocol: match non_empty("MIN_PROTOCOL") {
                Some(version) => version
                    .parse()
                    .map_err(|e| ConfigError(format!("invalid MIN_PROTOCOL {version:?}: {e}")))?,
                None => 0,
            },
            sound_memory: match non_empty("SOUND_MEMORY_MB") {
                Some(size) => size
                    .parse::<usize>()
                    .map_err(|e| ConfigError(format!("invalid SOUND_MEMORY_MB {size:?}: {e}")))?
                    .saturating_mul(1024 * 1024),
                None => SOUND_MEMORY,
            },
            header_timeout: HEADER_TIMEOUT,
            ping_interval: PING_INTERVAL,
        })
    }
}

fn parse_trusted_proxies(value: &str) -> Result<Vec<IpNet>, ConfigError> {
    value
        .split(',')
        .map(str::trim)
        .filter(|entry| !entry.is_empty())
        .map(|entry| {
            let invalid = |reason: &dyn fmt::Display| {
                ConfigError(format!("invalid trusted proxy CIDR {entry:?}: {reason}"))
            };
            let net: IpNet = entry.parse().map_err(|e| invalid(&e))?;
            // Peers are compared in canonical form, so mapped ranges must become IPv4 ranges.
            let canonical = net.addr().to_canonical();
            let prefix = if canonical.is_ipv4() && net.addr().is_ipv6() {
                net.prefix_len()
                    .checked_sub(96)
                    .ok_or_else(|| invalid(&"mapped ranges need at least 96 prefix bits"))?
            } else {
                net.prefix_len()
            };
            IpNet::new(canonical, prefix)
                .map(|net| net.trunc())
                .map_err(|e| invalid(&e))
        })
        .collect()
}

/// The address that the limits count. Only a trusted proxy may supply it. An IPv6 address is cut
/// to its first 64 bits, because one home has all the addresses below them.
pub fn request_source(
    peer: SocketAddr,
    cf_connecting_ip: Option<&str>,
    trusted_proxies: &[IpNet],
) -> IpAddr {
    let peer = peer.ip().to_canonical();
    let source = cf_connecting_ip
        .filter(|_| trusted_proxies.iter().any(|net| net.contains(&peer)))
        .and_then(|value| value.trim().parse::<IpAddr>().ok())
        .map_or(peer, |forwarded| forwarded.to_canonical());
    match source {
        IpAddr::V6(ip) => Ipv6Addr::from_bits(ip.to_bits() & (u128::MAX << 64)).into(),
        ipv4 => ipv4,
    }
}

/// The addresses that count as one when the server is full: for IPv6 the first 48 bits. One home
/// often has 256 networks of 64 bits, and some providers of tunnels give away 65,536.
pub(crate) fn neighbourhood(source: IpAddr) -> IpAddr {
    match source {
        IpAddr::V6(ip) => Ipv6Addr::from_bits(ip.to_bits() & (u128::MAX << 80)).into(),
        ipv4 => ipv4,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn defaults_and_environment_overrides() {
        let config = Config::from_lookup(|_| None).unwrap();
        assert_eq!(config.port, 8080);
        assert_eq!(config.database_file, PathBuf::from("metroserver.db"));
        assert_eq!(config.trusted_proxies.len(), 2);
        let config = Config::from_lookup(|key| {
            Some(match key {
                "PORT" => "9000".into(),
                _ => String::new(),
            })
        })
        .unwrap();
        assert_eq!(config.port, 9000);
        assert_eq!(config.database_file, PathBuf::from("metroserver.db"));
        assert!(config.trusted_proxies.is_empty());
        for port in ["abc", "123456", "-1"] {
            assert!(Config::from_lookup(|k| (k == "PORT").then(|| port.into())).is_err());
        }
    }

    #[test]
    fn trusted_ranges_are_masked_and_unmapped() {
        let nets =
            parse_trusted_proxies(" 10.1.2.3/8, , ::ffff:192.0.2.123/120, ::1/128 ").unwrap();
        assert_eq!(
            nets.iter().map(ToString::to_string).collect::<Vec<_>>(),
            ["10.0.0.0/8", "192.0.2.0/24", "::1/128"]
        );
        for input in ["::ffff:192.0.2.1/95", "127.0.0.1", "bad", "fe80::1%lo/64"] {
            assert!(parse_trusted_proxies(input).is_err(), "{input}");
        }
    }

    #[test]
    fn only_trusted_peers_can_forward_one_valid_address() {
        let nets = parse_trusted_proxies("127.0.0.0/8,::1/128").unwrap();
        for (peer, forwarded, expected) in [
            ("127.0.0.1:123", " 203.0.113.1 ", "203.0.113.1"),
            ("198.51.100.1:123", "203.0.113.1", "198.51.100.1"),
            (
                "[::ffff:127.0.0.1]:123",
                "::ffff:203.0.113.1",
                "203.0.113.1",
            ),
            ("[::1]:123", "2001:0db8:1:2::1", "2001:db8:1:2::"),
            ("[::1]:123", "203.0.113.1, 203.0.113.2", "::"),
            ("127.0.0.1:123", "not-an-address", "127.0.0.1"),
        ] {
            let source = request_source(peer.parse().unwrap(), Some(forwarded), &nets);
            assert_eq!(source.to_string(), expected);
        }
        let peer = "127.0.0.1:123".parse().unwrap();
        assert_eq!(request_source(peer, None, &nets), peer.ip());
        assert_eq!(request_source(peer, Some("203.0.113.1"), &[]), peer.ip());
    }
}
