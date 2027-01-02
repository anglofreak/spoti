// Spotishit - an open music player framework.
// Copyright (C) 2026 Spotishit contributors. Portions are derived from the
// upstream projects listed in NOTICE.md, whose authors retain their copyright.
//
// This file is part of Spotishit and is distributed under the terms of the
// GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
// the project root. Spotishit is not affiliated with, endorsed by, or
// sponsored by any music streaming service.

//! Who gives something up when the server is full. The limits of `config.rs` count single
//! addresses, and somebody with many of them could still take every room or every connection. While
//! there is room, nothing of this has an effect.

use crate::{
    client::Client,
    config::*,
    server::{Registry, Room, Server},
};
use std::{collections::HashMap, net::IpAddr, sync::Arc};

impl Registry {
    /// Closes one connection of the neighbourhood that has the most, if a newcomer has clearly
    /// fewer. Returns whether there is one.
    pub(crate) fn displace_for(&self, newcomer: IpAddr) -> bool {
        let mut count = HashMap::<IpAddr, usize>::new();
        let open = || self.clients.values().filter(|client| !client.is_closed());
        for client in open() {
            *count.entry(neighbourhood(client.source)).or_default() += 1;
        }
        let own = count.get(&neighbourhood(newcomer)).copied().unwrap_or(0);
        let most = count.values().copied().max().unwrap_or(0);
        if most <= FAIR_CONNECTIONS.max(own + 1) {
            return false;
        }
        // Somebody outside a room loses the least, and of several the one who came last.
        let place =
            |client: &&Arc<Client>| (client.room().is_some(), u64::MAX - client.connection_id);
        let victim = open()
            .filter(|client| count[&neighbourhood(client.source)] == most)
            .min_by_key(place);
        if let Some(victim) = victim {
            victim.hard_close();
        }
        victim.is_some()
    }
}

impl Server {
    /// The room that ends when the server has no place for a new one: only one that never had
    /// company. Those of a neighbourhood with many rooms go first, then those in which nothing
    /// has happened for a while.
    pub(crate) fn room_to_give_up(&self, registry: &Registry) -> Option<Arc<Room>> {
        let mut count = HashMap::<IpAddr, usize>::new();
        let creator = |room: &Room| room.inner.read().creator.map(neighbourhood);
        for home in registry.rooms.values().filter_map(|room| creator(room)) {
            *count.entry(home).or_default() += 1;
        }
        let quiet_since = self.now_ms() - LONELY_ROOM_TIMEOUT.as_millis() as i64;
        registry
            .rooms
            .values()
            .filter_map(|room| {
                let inner = room.inner.read();
                let home = inner.creator.map(neighbourhood);
                let rooms = home.map_or(1, |home| count[&home]);
                let many = if rooms > FAIR_ROOMS { rooms } else { 0 };
                let quiet = (1..=quiet_since).contains(&inner.active_at);
                let gives_way = many > 0 || quiet;
                (!inner.had_company && gives_way).then_some((
                    many,
                    std::cmp::Reverse(inner.active_at),
                    room,
                ))
            })
            // A room in which a request is being carried out is left alone.
            .filter(|(_, _, room)| room.sync_gate.try_lock().is_ok())
            .max_by_key(|(many, quiet, _)| (*many, *quiet))
            .map(|(_, _, room)| room.clone())
    }
}
