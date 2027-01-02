// Spotishit - an open music player framework.
// Copyright (C) 2026 Spotishit contributors. Portions are derived from the
// upstream projects listed in NOTICE.md, whose authors retain their copyright.
//
// This file is part of Spotishit and is distributed under the terms of the
// GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
// the project root. Spotishit is not affiliated with, endorsed by, or
// sponsored by any music streaming service.

//! How often somebody may do something: a number of times within a window that starts with the
//! first time. Used for addresses, seats and connections.

use crate::config::MAX_REMEMBERED_SOURCES;
use std::{
    collections::HashMap,
    net::IpAddr,
    time::{Duration, Instant},
};

#[derive(Clone, Copy, Debug)]
pub(crate) struct Limit {
    pub times: usize,
    pub window: Duration,
}

/// What one of them has used up.
#[derive(Clone, Copy, Debug, Default)]
pub struct Used {
    since: Option<Instant>,
    times: usize,
}
impl Used {
    fn is_over(&self, limit: Limit, now: Instant) -> bool {
        self.since
            .is_none_or(|since| now.duration_since(since) >= limit.window)
    }
    /// How long nothing more is allowed, or `None` while something is left.
    fn wait(&self, limit: Limit, now: Instant) -> Option<Duration> {
        let since = self.since.filter(|_| !self.is_over(limit, now))?;
        (self.times >= limit.times).then(|| limit.window - now.duration_since(since))
    }
    /// Counts one more, or says how long to wait.
    pub(crate) fn count(&mut self, limit: Limit, now: Instant) -> Result<(), Duration> {
        if self.is_over(limit, now) {
            *self = Self {
                since: Some(now),
                times: 0,
            };
        }
        if let Some(wait) = self.wait(limit, now) {
            return Err(wait);
        }
        self.times += 1;
        Ok(())
    }
}

/// Bytes that somebody may use: so many at once, and then so many a second.
#[derive(Clone, Copy, Debug)]
pub(crate) struct Allowance {
    pub at_once: usize,
    pub per_second: usize,
}
/// What is left of an allowance.
#[derive(Clone, Copy, Debug, Default)]
pub(crate) struct Spent {
    /// Bytes that have not been earned back.
    bytes: usize,
    at: Option<Instant>,
}
impl Spent {
    fn earn(&mut self, allowance: Allowance, now: Instant) {
        let since = self.at.map_or(Duration::ZERO, |at| now.duration_since(at));
        let earned = since.as_millis().min(3_600_000) as usize * allowance.per_second / 1000;
        if earned > 0 || self.at.is_none() {
            self.bytes = self.bytes.saturating_sub(earned);
            self.at = Some(now);
        }
    }
    /// Whether this many bytes can still be used.
    pub fn has(&mut self, bytes: usize, allowance: Allowance, now: Instant) -> bool {
        self.earn(allowance, now);
        self.bytes + bytes <= allowance.at_once
    }
    /// How long nothing is left, or `None` while something is. The last use may go beyond the
    /// limit, because its size is only known afterwards.
    pub fn wait(&mut self, allowance: Allowance, now: Instant) -> Option<Duration> {
        self.earn(allowance, now);
        let over = (self.bytes + 1).checked_sub(allowance.at_once)?;
        (over > 0)
            .then(|| Duration::from_millis((over * 1000).div_ceil(allowance.per_second) as u64))
    }
    pub fn add(&mut self, bytes: usize) {
        self.bytes += bytes;
    }
}

/// The same for every address. Forgets the oldest one when too many are remembered, so that
/// somebody with countless addresses cannot fill the memory.
#[derive(Debug)]
pub(crate) struct Sources {
    limit: Limit,
    used: HashMap<IpAddr, Used>,
}
impl Sources {
    pub fn new(limit: Limit) -> Self {
        Self {
            limit,
            used: HashMap::new(),
        }
    }
    pub fn len(&self) -> usize {
        self.used.len()
    }
    pub fn clear(&mut self) {
        self.used.clear();
    }
    /// Addresses are kept no longer than they matter.
    pub fn forget_old(&mut self, now: Instant) {
        self.used.retain(|_, used| !used.is_over(self.limit, now));
    }
    pub fn wait(&self, source: IpAddr, now: Instant) -> Option<Duration> {
        self.used.get(&source)?.wait(self.limit, now)
    }
    pub fn count(&mut self, source: IpAddr, now: Instant) -> Result<(), Duration> {
        if self.used.len() >= MAX_REMEMBERED_SOURCES && !self.used.contains_key(&source) {
            self.forget_old(now);
            if self.used.len() >= MAX_REMEMBERED_SOURCES
                && let Some(oldest) = self
                    .used
                    .iter()
                    .min_by_key(|(_, used)| used.since)
                    .map(|(source, _)| *source)
            {
                self.used.remove(&oldest);
            }
        }
        self.used.entry(source).or_default().count(self.limit, now)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const LIMIT: Limit = Limit {
        times: 2,
        window: Duration::from_secs(10),
    };

    #[test]
    fn a_window_starts_with_the_first_time_and_ends_as_a_whole() {
        let start = Instant::now();
        let at = |seconds| start + Duration::from_secs(seconds);
        let mut used = Used::default();
        assert_eq!(used.count(LIMIT, at(0)), Ok(()));
        assert_eq!(used.count(LIMIT, at(9)), Ok(()));
        assert_eq!(used.count(LIMIT, at(9)), Err(Duration::from_secs(1)));
        // Trying again and again does not make the wait longer.
        assert_eq!(used.count(LIMIT, at(10)), Ok(()));
        assert_eq!(used.count(LIMIT, at(11)), Ok(()));
        assert_eq!(used.count(LIMIT, at(12)), Err(Duration::from_secs(8)));
    }

    #[test]
    fn an_allowance_is_earned_back_by_the_second() {
        const ALLOWANCE: Allowance = Allowance {
            at_once: 1000,
            per_second: 100,
        };
        let start = Instant::now();
        let at = |ms| start + Duration::from_millis(ms);
        let mut spent = Spent::default();
        assert!(spent.has(1000, ALLOWANCE, at(0)));
        assert!(!spent.has(1001, ALLOWANCE, at(0)));
        spent.add(900);
        assert_eq!(spent.wait(ALLOWANCE, at(0)), None);
        spent.add(300);
        let wait = spent.wait(ALLOWANCE, at(0)).unwrap();
        assert_eq!(wait, Duration::from_millis(2010));
        assert_eq!(spent.wait(ALLOWANCE, at(0) + wait), None);
        // Many questions in a short time do not lose what is earned between them.
        let mut spent = Spent::default();
        spent.wait(ALLOWANCE, at(0));
        spent.add(1000);
        for ms in 0..=1000 {
            spent.wait(ALLOWANCE, at(ms));
        }
        assert!(spent.has(100, ALLOWANCE, at(1000)));
        assert!(!spent.has(101, ALLOWANCE, at(1000)));
        assert!(spent.has(1000, ALLOWANCE, at(100_000_000)));
    }

    #[test]
    fn the_oldest_address_makes_room_for_a_new_one() {
        let start = Instant::now();
        let mut sources = Sources::new(LIMIT);
        for i in 0..MAX_REMEMBERED_SOURCES as u32 + 5 {
            let now = start + Duration::from_micros(i.into());
            sources.count(IpAddr::from(i.to_be_bytes()), now).unwrap();
        }
        assert_eq!(sources.len(), MAX_REMEMBERED_SOURCES);
        assert!(!sources.used.contains_key(&IpAddr::from([0, 0, 0, 4])));
        assert!(sources.used.contains_key(&IpAddr::from([0, 0, 0, 5])));
        sources.forget_old(start + Duration::from_secs(11));
        assert_eq!(sources.len(), 0);
    }
}
