// Spotishit - an open music player framework.
// Copyright (C) 2026 Spotishit contributors. Portions are derived from the
// upstream projects listed in NOTICE.md, whose authors retain their copyright.
//
// This file is part of Spotishit and is distributed under the terms of the
// GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
// the project root. Spotishit is not affiliated with, endorsed by, or
// sponsored by any music streaming service.

//! The sound of a room. The host's app shares the file that it plays, and the guests' apps play the
//! same one, so that everybody hears the same recording. It goes in pieces over plain requests,
//! because a large message would hold up the small ones that keep everybody in time. The pieces are
//! held in memory only, for as long as the room plays the song or is about to.

use crate::{
    client::{Client, broadcast},
    config::*,
    limits::Spent,
    server::{
        AppResult, RequestContext, Server, current_room, decode, error, generate_token,
        require_host,
    },
    state::RoomInner,
    validation::{valid_mime, valid_track_id},
    wire::{DecodedRequest, pb},
};
use bytes::Bytes;
use parking_lot::Mutex;
use std::{
    collections::HashMap,
    fmt,
    net::IpAddr,
    sync::{
        Arc, Weak,
        atomic::{AtomicUsize, Ordering},
    },
    time::Instant,
};
use tokio::{
    sync::{Notify, Semaphore},
    time::timeout,
};

/// One song of a room, as the file that the host plays.
pub struct Sound {
    /// Opens the sound. Only people in the room are told it.
    id: String,
    /// Lets the host's app add pieces.
    key: String,
    mime: String,
    size: usize,
    /// The neighbourhood of the host who shares it.
    source: IpAddr,
    pieces: Mutex<Vec<Option<Bytes>>>,
    arrived: Notify,
    /// The memory that all sounds have been promised.
    promised: Arc<AtomicUsize>,
}
impl fmt::Debug for Sound {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_tuple("Sound").field(&self.size).finish()
    }
}
impl Drop for Sound {
    fn drop(&mut self) {
        self.promised.fetch_sub(self.size, Ordering::Relaxed);
    }
}
impl Sound {
    fn piece_length(&self, index: usize) -> Option<usize> {
        let start = index.checked_mul(SOUND_PIECE_BYTES)?;
        (start < self.size).then(|| (self.size - start).min(SOUND_PIECE_BYTES))
    }
    fn is_whole(&self) -> bool {
        self.pieces.lock().iter().all(Option::is_some)
    }
}

/// What a room knows of one song: its file, or that the host cannot share it.
#[derive(Debug)]
pub struct Shared {
    track_id: String,
    sound: Option<Arc<Sound>>,
}
impl Shared {
    fn info(&self) -> pb::SharedSound {
        let sound = self.sound.as_deref();
        pb::SharedSound {
            track_id: self.track_id.clone(),
            sound_id: sound.map(|s| s.id.clone()).unwrap_or_default(),
            size: sound.map_or(0, |s| s.size as i64),
            mime: sound.map(|s| s.mime.clone()).unwrap_or_default(),
        }
    }
}

#[derive(Debug)]
pub(crate) struct Sounds {
    by_id: Mutex<HashMap<String, Weak<Sound>>>,
    promised: Arc<AtomicUsize>,
    /// Bytes that have been sent, against what the connection of the server can carry.
    sent: Mutex<Spent>,
    waiting: Semaphore,
}
impl Default for Sounds {
    fn default() -> Self {
        Self {
            by_id: Mutex::default(),
            promised: Arc::default(),
            sent: Mutex::default(),
            waiting: Semaphore::new(MAX_WAITING_FOR_SOUND),
        }
    }
}

/// How a request for a piece ends.
pub(crate) enum Piece {
    Here(Bytes),
    /// The host's app does not have it yet. Asking again is right.
    NotYet,
    /// There is no such sound, or no longer.
    Gone,
    Busy,
}

impl RoomInner {
    pub(crate) fn sound_infos(&self) -> Vec<pb::SharedSound> {
        self.sounds.iter().map(Shared::info).collect()
    }
    fn tell_sounds(&self) {
        let sounds = pb::SoundsPayload {
            sounds: self.sound_infos(),
        };
        let clients = self.online().filter(|c| c.has_feature(FEATURE_SOUND));
        broadcast(clients, MSG_TYPE_SOUNDS, &sounds);
    }
    /// Another person leads now, whose app cannot finish what the last one has begun.
    pub(crate) fn drop_unfinished_sounds(&mut self) {
        let before = self.sounds.len();
        self.sounds
            .retain(|shared| shared.sound.as_ref().is_some_and(|sound| sound.is_whole()));
        if self.sounds.len() != before {
            self.tell_sounds();
        }
    }
}

impl Server {
    /// The host's app says which file it plays for a song, or that it cannot share one.
    pub(crate) async fn offer_sound(
        &self,
        client: &Arc<Client>,
        request: &DecodedRequest,
        context: &mut RequestContext,
    ) -> AppResult {
        let p: pb::OfferSoundPayload = decode(request, "Invalid offer sound payload")?;
        if !valid_track_id(&p.track_id) {
            return Err(error("invalid_track_info", "Track ID is invalid"));
        }
        let room = current_room(client)?;
        let _gate = room.sync_gate.lock().await;
        let mut inner = room.inner.write();
        require_host(&inner, client, "Only the host can share sound")?;
        inner.sounds.retain(|shared| shared.track_id != p.track_id);
        while inner.sounds.len() >= MAX_SOUNDS_PER_ROOM {
            let oldest = inner
                .sounds
                .iter()
                .position(|shared| !inner.state.is_current(&shared.track_id))
                .unwrap_or(0);
            inner.sounds.remove(oldest);
        }
        // A file that is refused is still told as one that is not shared, so that nobody waits.
        let made = self.new_sound(&p, client);
        let track_id = p.track_id;
        inner.sounds.push(Shared {
            track_id: track_id.clone(),
            sound: made.as_ref().ok().cloned().flatten(),
        });
        inner.tell_sounds();
        let sound = made?;
        context.reply(
            client,
            MSG_TYPE_SOUND_OFFERED,
            &pb::SoundOfferedPayload {
                track_id,
                sound_id: sound.as_ref().map(|s| s.id.clone()).unwrap_or_default(),
                key: sound.as_ref().map(|s| s.key.clone()).unwrap_or_default(),
            },
        );
        Ok(())
    }
    fn new_sound(
        &self,
        p: &pb::OfferSoundPayload,
        client: &Client,
    ) -> AppResult<Option<Arc<Sound>>> {
        if p.size <= 0 {
            return Ok(None);
        }
        let size = usize::try_from(p.size).unwrap_or(usize::MAX);
        if size > MAX_SOUND_BYTES || !valid_mime(&p.mime) {
            return Err(error("sound_refused", "This file cannot be shared"));
        }
        let busy = || error("sound_busy", "Too much sound is shared at the moment");
        let sounds = &self.sounds;
        let mut by_id = sounds.by_id.lock();
        by_id.retain(|_, sound| sound.strong_count() > 0);
        let source = neighbourhood(client.source);
        let theirs: usize = by_id
            .values()
            .filter_map(Weak::upgrade)
            .filter(|sound| sound.source == source)
            .map(|sound| sound.size)
            .sum();
        let all = sounds.promised.load(Ordering::Relaxed);
        if all + size > self.config.sound_memory
            || theirs + size > self.config.sound_memory / 2
            || sounds
                .sent
                .lock()
                .wait(SOUND_OFFERS, Instant::now())
                .is_some()
        {
            return Err(busy());
        }
        sounds.promised.fetch_add(size, Ordering::Relaxed);
        let sound = Arc::new(Sound {
            id: generate_token(),
            key: generate_token(),
            mime: p.mime.clone(),
            size,
            source,
            pieces: Mutex::new(vec![None; size.div_ceil(SOUND_PIECE_BYTES)]),
            arrived: Notify::new(),
            promised: sounds.promised.clone(),
        });
        by_id.insert(sound.id.clone(), Arc::downgrade(&sound));
        Ok(Some(sound))
    }

    fn sound(&self, id: &str) -> Option<Arc<Sound>> {
        self.sounds.by_id.lock().get(id)?.upgrade()
    }
    /// Whether a piece of this sound may be added with this key, and how long it has to be.
    pub(crate) fn expected_piece(&self, id: &str, index: usize, key: &str) -> Option<usize> {
        let sound = self.sound(id).filter(|sound| sound.key == key)?;
        sound.piece_length(index)
    }
    /// Returns whether the piece fits. One that is there already stays as it is.
    pub(crate) fn add_piece(&self, id: &str, index: usize, piece: Bytes) -> bool {
        let Some(sound) = self.sound(id) else {
            return false;
        };
        if sound.piece_length(index) != Some(piece.len()) {
            return false;
        }
        sound.pieces.lock()[index].get_or_insert(piece);
        sound.arrived.notify_waiters();
        true
    }
    /// Waits a while for a piece that the host's app has not sent yet.
    pub(crate) async fn piece(&self, id: &str, index: usize) -> Piece {
        let found = self.sound(id);
        let Some(sound) = found.filter(|sound| sound.piece_length(index).is_some()) else {
            return Piece::Gone;
        };
        let sent = || self.sounds.sent.lock().wait(SOUND_BYTES, Instant::now());
        if sent().is_some() {
            return Piece::Busy;
        }
        let Ok(_waiting) = self.sounds.waiting.try_acquire() else {
            return Piece::Busy;
        };
        // A room that lets go of the sound must not keep it for those who still wait.
        let pieces = Arc::downgrade(&sound);
        drop(sound);
        let arrival = async {
            loop {
                let sound = pieces.upgrade()?;
                let arrived = sound.arrived.notified();
                tokio::pin!(arrived);
                arrived.as_mut().enable();
                if let Some(piece) = sound.pieces.lock()[index].clone() {
                    return Some(piece);
                }
                // Looks again now and then, because nobody says when a sound goes.
                let _ = timeout(SOUND_LOOK_INTERVAL, arrived).await;
            }
        };
        match timeout(SOUND_WAIT, arrival).await {
            Ok(Some(piece)) => {
                self.sounds.sent.lock().add(piece.len());
                Piece::Here(piece)
            }
            Ok(None) => Piece::Gone,
            Err(_) => Piece::NotYet,
        }
    }
}
