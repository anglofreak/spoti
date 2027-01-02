/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */

/*
 * Play count page script.
 *
 * Runs at document start inside the Spotify Web Player page that Spotishit keeps in a hidden
 * WebView while "Count plays on Spotify" is on (see com.music.spotui.playcount.PlayCountPage).
 * The page plays the same track as Spotishit's own player, so the listen is recorded by Spotify
 * as an ordinary Web Player play. This script:
 *
 *  - keeps every media element of the page muted, so only Spotishit is heard and the page never
 *    asks Android for audio focus (Chromium requests focus only for media that can be heard);
 *  - names the page's playback device "__DEVICE_NAME__", registers it without volume control
 *    (so a Spotify app on the phone does not take the volume keys for it), and reports its id;
 *  - forwards the Spotify Connect player commands that reach the page from other devices, so
 *    Spotishit's player can follow them;
 *  - reports the page player's state with its shuffle and repeat, and runs pause, resume, seek,
 *    shuffle and repeat on the page player;
 *  - keeps the page small: no service worker, and an interface that is never drawn (see "interface"
 *    below), because the page's player works without either;
 *  - plays songs at the speed Spotishit plays at (the rate command, 0.5x to 2x), so the page keeps
 *    step with what the listener hears;
 *  - while "Leave out advertisements" is on (shortAds), takes the advertisement items out of every
 *    player queue that Spotify sends, before the player reads it, wherever the queue comes from: the
 *    replies to the page's own reports, the replies to a state the page turned down, and the states
 *    pushed over the dealer WebSocket. A queue whose current state is such an item starts at the song
 *    behind it, so the player neither asks for the item's audio nor loads it (see "queue" below);
 *  - keeps one way out: an item whose song cannot be found plays muted at the highest playback rate
 *    the browser allows, so it does not hold the page, and it is reported to the host (PageAdFilter
 *    then lets that item's own requests through).
 *
 * Host -> page: window.__spPlayCount.run({cmd, ...})
 * Page -> host: one JSON string per message through window.SpotishitPlayCount.postMessage:
 *   {t:"ready"} | {t:"device", id, name} | {t:"state", ...} | {t:"command", text} | {t:"log", m}
 *   | {t:"queue", ad}
 */
(function () {
  if (window.__spPlayCount) return;

  var DEVICE_NAME = "__DEVICE_NAME__";
  // Elements are muted and also kept at a volume too low to hear, in case a mute is undone. The
  // page reports itself visible (below), so Chromium keeps muted media playing.
  var INAUDIBLE = 0.001;
  // "Leave out advertisements": set by the host when the page loads and by the adMode command.
  var shortAds = "__SHORT_ADS__" === "1";
  // The highest rate Chromium accepts for a media element.
  var AD_RATE = 16;
  // Media elements the page has created or played, including ones never attached to the document.
  var seenMedia = [];
  var rememberMedia = function (el) {
    if (!el || seenMedia.indexOf(el) >= 0) return;
    seenMedia.push(el);
    if (seenMedia.length > 16) seenMedia.shift();
  };
  var adNow = false;
  // The speed Spotishit plays at, set by the rate command. Songs play at it on the page too, so the
  // page keeps step with what the listener hears; the host sends 1 while it replays missed plays.
  var musicRate = 1;
  var rawRateGet = function (el) { return el.playbackRate; };
  var rawRateSet = function (el, v) { el.playbackRate = v; };
  var rawDefaultRateGet = function (el) { return el.defaultPlaybackRate; };
  var rawDefaultRateSet = function (el, v) { el.defaultPlaybackRate = v; };
  var wantedRate = function () { return shortAds && adNow ? AD_RATE : musicRate; };

  // Gives an element the rate it should have now: AD_RATE for a shortened advertisement, otherwise
  // the music rate. The default rate is set as well, because loading a new source (such as the next
  // item in an advertisement break) resets an element's rate to its default rate.
  var applyRate = function (el) {
    try {
      if (!el) return;
      var rate = wantedRate();
      if (rate !== 1) {
        el.__spRate = true;
        if (rawDefaultRateGet(el) !== rate) rawDefaultRateSet(el, rate);
        if (rawRateGet(el) !== rate) rawRateSet(el, rate);
      } else if (el.__spRate || rawRateGet(el) !== 1 || rawDefaultRateGet(el) !== 1) {
        el.__spRate = false;
        if (rawDefaultRateGet(el) !== 1) rawDefaultRateSet(el, 1);
        if (rawRateGet(el) !== 1) rawRateSet(el, 1);
      }
    } catch (e) { /* the element keeps its rate */ }
  };
  var fastIfAd = function (el) {
    if (shortAds && adNow) applyRate(el);
  };
  var refreshRates = function () {
    var dom = document && typeof document.querySelectorAll === "function"
      ? Array.prototype.slice.call(document.querySelectorAll("audio,video")) : [];
    seenMedia.concat(dom).forEach(applyRate);
  };
  var setAdNow = function (value) {
    var next = !!value;
    var changed = adNow !== next;
    adNow = next;
    if (changed || adNow) refreshRates();
    if (changed && adNow && shortAds) log("advertisement item: played muted at " + AD_RATE + "x");
  };

  function post(message) {
    try {
      var channel = window.SpotishitPlayCount;
      if (channel && typeof channel.postMessage === "function") channel.postMessage(JSON.stringify(message));
    } catch (e) { /* the host is gone */ }
  }

  function log(text) { post({ t: "log", m: String(text).slice(0, 300) }); }

  // The page is never on screen. It is told that it is visible so that its timers are not slowed
  // down the way a background tab's are, which would delay its replies to Spotify Connect.
  try {
    Object.defineProperty(Document.prototype, "hidden", { configurable: true, get: function () { return false; } });
    Object.defineProperty(Document.prototype, "visibilityState", { configurable: true, get: function () { return "visible"; } });
    document.addEventListener("visibilitychange", function (e) { e.stopImmediatePropagation(); }, true);
  } catch (e) { /* the real values stay */ }

  // Because the page counts as visible, Chromium would lay out, paint and animate the Web Player's
  // interface at the display's refresh rate, and drive that from Spotishit's main thread, although
  // nothing of it is ever drawn. The document is therefore not rendered at all, CSS animations are
  // off, and animation-frame callbacks run at most twice a second. Media and timers are unaffected.
  try {
    var unrendered = document.createElement("style");
    unrendered.textContent = "html,body{display:none!important}" +
      "*,*::before,*::after{animation:none!important;transition:none!important}";
    (document.head || document.documentElement).appendChild(unrendered);
    window.requestAnimationFrame = function (callback) {
      return window.setTimeout(function () { callback(performance.now()); }, 500);
    };
    window.cancelAnimationFrame = function (id) { window.clearTimeout(id); };
  } catch (e) { /* the page renders normally */ }

  // ---- service worker --------------------------------------------------------------------

  // The Web Player's service worker downloads every part of the site in advance (about 260 files,
  // again for each release) and keeps copies of its replies. The hidden page needs a few of them, so
  // it reports that it has no service workers, which the Web Player checks for. A worker and the
  // copies left by an earlier load are removed.
  try {
    if (navigator.serviceWorker) {
      navigator.serviceWorker.getRegistrations().then(function (list) {
        list.forEach(function (registration) { registration.unregister(); });
      }).catch(function () {});
      if (window.caches) {
        caches.keys().then(function (names) { names.forEach(function (name) { caches.delete(name); }); }).catch(function () {});
      }
      delete Navigator.prototype.serviceWorker;
    }
  } catch (e) { log("service worker kept: " + e); }

  // ---- interface -------------------------------------------------------------------------

  // The Web Player creates its services (player, devices, streaming) first and hands them to React,
  // which then builds the interface: about 1,800 elements that are drawn again with every change of
  // the player and that load the home page, the library and their scripts. React does all of its work
  // in empty messages (null) it sends to itself over a MessageChannel; the messages of other scripts,
  // such as reCAPTCHA, carry data. React's first message after the player exists is kept back, so the
  // interface is never built, and the services are read from the registry they were entered in. The
  // interface is built as usual when the registry was not seen, or when the page is not signed in: it
  // then leads to the sign-in page, which the host recognises.
  var PLAYER = Symbol.for("PlayerAPI");
  var registry = null;
  var interfaceHeld = false;
  var service = function (name) {
    var entry = registry && registry.get(Symbol.for(name));
    return (entry && entry.instance) || null;
  };
  var playerReady = function () {
    var player = service("PlayerAPI");
    return !!player && typeof player.getState === "function";
  };
  var signedIn = function () {
    try {
      return JSON.parse(atob(document.getElementById("appServerConfig").textContent)).isAnonymous === false;
    } catch (e) { return false; }
  };
  try {
    var ownSet = Map.prototype.set;
    Map.prototype.set = function (key, value) {
      if (key === PLAYER) {
        registry = this;
        Map.prototype.set = ownSet;
      }
      return ownSet.call(this, key, value);
    };
    var OwnChannel = window.MessageChannel;
    var onmessage = Object.getOwnPropertyDescriptor(MessagePort.prototype, "onmessage");
    window.MessageChannel = function () {
      var channel = new OwnChannel();
      Object.defineProperty(channel.port1, "onmessage", {
        configurable: true,
        get: function () { return onmessage.get.call(this); },
        set: function (work) {
          onmessage.set.call(this, function (event) {
            if (event.data !== null || !(interfaceHeld || (playerReady() && signedIn()))) {
              work.call(this, event);
            } else if (!interfaceHeld) {
              interfaceHeld = true;
              boot();
            }
          });
        }
      });
      return channel;
    };
  } catch (e) { log("the interface is built: " + e); }

  // Some tracks come with a short looping video that the Web Player shows beside the track. The
  // page is never on screen, so it reports that it cannot play video codecs: the player then
  // neither downloads nor decodes those videos, and no hardware video decoder runs for the whole
  // track. Track audio arrives as audio-only streams (for example audio/mp4 with mp4a) and is
  // unaffected.
  try {
    var VIDEO_CODEC = /\b(avc[13]|hev1|hvc1|vp0?[89]|av01|dvh[1e])/i;
    var declined = false;
    var isVideo = function (type) { return VIDEO_CODEC.test(String(type)); };
    var decline = function () { if (!declined) { declined = true; log("video streams declined"); } };
    var supported = MediaSource.isTypeSupported;
    MediaSource.isTypeSupported = function (type) {
      if (isVideo(type)) { decline(); return false; }
      return supported.call(MediaSource, type);
    };
    var addSourceBuffer = MediaSource.prototype.addSourceBuffer;
    MediaSource.prototype.addSourceBuffer = function (type) {
      if (isVideo(type)) { decline(); throw new DOMException("Video is not played on this page", "NotSupportedError"); }
      return addSourceBuffer.apply(this, arguments);
    };
    var canPlayType = HTMLMediaElement.prototype.canPlayType;
    HTMLMediaElement.prototype.canPlayType = function (type) {
      return isVideo(type) ? "" : canPlayType.apply(this, arguments);
    };
  } catch (e) { log("video guard not installed: " + e); }

  // ---- inaudible media -------------------------------------------------------------------

  try {
    var proto = HTMLMediaElement.prototype;
    var volume = Object.getOwnPropertyDescriptor(proto, "volume");
    var muted = Object.getOwnPropertyDescriptor(proto, "muted");
    var rateDesc = Object.getOwnPropertyDescriptor(proto, "playbackRate");
    var defaultRateDesc = Object.getOwnPropertyDescriptor(proto, "defaultPlaybackRate");
    var srcDesc = Object.getOwnPropertyDescriptor(proto, "src");
    var srcObjectDesc = Object.getOwnPropertyDescriptor(proto, "srcObject");
    if (rateDesc && rateDesc.get && rateDesc.set) {
      rawRateGet = function (el) { return rateDesc.get.call(el); };
      rawRateSet = function (el, v) { rateDesc.set.call(el, v); };
    }
    if (defaultRateDesc && defaultRateDesc.get && defaultRateDesc.set) {
      rawDefaultRateGet = function (el) { return defaultRateDesc.get.call(el); };
      rawDefaultRateSet = function (el, v) { defaultRateDesc.set.call(el, v); };
    }
    var play = proto.play;
    var load = proto.load;
    var quiet = function (el) {
      try {
        if (!muted.get.call(el)) muted.set.call(el, true);
        if (volume.get.call(el) > INAUDIBLE) volume.set.call(el, INAUDIBLE);
      } catch (e) { /* not a usable element */ }
    };
    // The Web Player keeps its audio elements detached from the document, where document-level
    // listeners never fire. Listeners are therefore attached to each element directly.
    var hookMedia = function (el) {
      if (!el) return;
      rememberMedia(el);
      if (el.__spHooked || typeof el.addEventListener !== "function") return;
      el.__spHooked = true;
      var sync = function () { quiet(el); applyRate(el); };
      ["play", "playing", "loadedmetadata", "loadeddata", "canplay"].forEach(function (name) {
        el.addEventListener(name, sync);
      });
      el.addEventListener("volumechange", function () { quiet(el); });
      el.addEventListener("ratechange", function () {
        if (rawRateGet(el) !== wantedRate()) applyRate(el);
      });
      el.addEventListener("timeupdate", function () { fastIfAd(el); });
    };
    // The page reads back the volume, mute state and playback rate it asked for; the element itself
    // stays muted and plays at wantedRate().
    Object.defineProperty(proto, "volume", {
      configurable: true,
      get: function () { return typeof this.__spAsked === "number" ? this.__spAsked : volume.get.call(this); },
      set: function (v) { this.__spAsked = Number(v); volume.set.call(this, Math.min(Number(v) || 0, INAUDIBLE)); }
    });
    Object.defineProperty(proto, "muted", {
      configurable: true,
      get: function () { return !!this.__spMuted; },
      set: function (v) { this.__spMuted = !!v; quiet(this); }
    });
    if (rateDesc && rateDesc.get && rateDesc.set) {
      Object.defineProperty(proto, "playbackRate", {
        configurable: true,
        get: function () { return typeof this.__spAskedRate === "number" ? this.__spAskedRate : rawRateGet(this); },
        set: function (v) { this.__spAskedRate = Number(v) || 1; hookMedia(this); applyRate(this); }
      });
    }
    if (defaultRateDesc && defaultRateDesc.get && defaultRateDesc.set) {
      Object.defineProperty(proto, "defaultPlaybackRate", {
        configurable: true,
        get: function () { return typeof this.__spAskedDefaultRate === "number" ? this.__spAskedDefaultRate : rawDefaultRateGet(this); },
        set: function (v) { this.__spAskedDefaultRate = Number(v) || 1; hookMedia(this); applyRate(this); }
      });
    }
    if (srcDesc && srcDesc.set && srcDesc.configurable) {
      Object.defineProperty(proto, "src", {
        configurable: true,
        get: srcDesc.get,
        set: function (v) { hookMedia(this); quiet(this); srcDesc.set.call(this, v); applyRate(this); }
      });
    }
    if (srcObjectDesc && srcObjectDesc.set && srcObjectDesc.configurable) {
      Object.defineProperty(proto, "srcObject", {
        configurable: true,
        get: srcObjectDesc.get,
        set: function (v) { hookMedia(this); quiet(this); srcObjectDesc.set.call(this, v); applyRate(this); }
      });
    }
    proto.play = function () { hookMedia(this); quiet(this); applyRate(this); return play.apply(this, arguments); };
    if (typeof load === "function") {
      proto.load = function () { hookMedia(this); quiet(this); var r = load.apply(this, arguments); applyRate(this); return r; };
    }
    if (typeof window.Audio === "function") {
      var OwnAudio = window.Audio;
      var QuietAudio = function (src) {
        var el = arguments.length ? new OwnAudio(src) : new OwnAudio();
        hookMedia(el);
        quiet(el);
        applyRate(el);
        return el;
      };
      QuietAudio.prototype = OwnAudio.prototype;
      window.Audio = QuietAudio;
    }
    if (typeof Document !== "undefined" && Document.prototype && typeof Document.prototype.createElement === "function") {
      var ownCreateElement = Document.prototype.createElement;
      Document.prototype.createElement = function (tag) {
        var el = ownCreateElement.apply(this, arguments);
        var lower = String(tag || "").toLowerCase();
        if (lower === "audio" || lower === "video") { hookMedia(el); quiet(el); applyRate(el); }
        return el;
      };
    }
    document.addEventListener("playing", function (e) { if (e.target instanceof HTMLMediaElement) { hookMedia(e.target); quiet(e.target); applyRate(e.target); } }, true);
    document.addEventListener("volumechange", function (e) { if (e.target instanceof HTMLMediaElement) quiet(e.target); }, true);
    document.addEventListener("timeupdate", function (e) { if (adNow && e.target instanceof HTMLMediaElement) fastIfAd(e.target); }, true);
  } catch (e) { log("media guard not installed: " + e); }

  // ---- device name and id ---------------------------------------------------------------

  var deviceId = "";
  var reportDevice = function (id, name) {
    if (!id || id === deviceId) return;
    deviceId = id;
    post({ t: "device", id: id, name: name || DEVICE_NAME });
  };

  // The page registers its playback device with a JSON body that carries the device id, the
  // name other Spotify apps show and what the device can do. The name is changed, and the device
  // is registered without volume control: its audio is muted, and a Spotify app on the same phone
  // that shows the device as playing would otherwise take the phone's volume keys for that
  // device's volume instead of leaving them to the music the listener hears. The id is reported
  // once Spotify has accepted the registration, because commands for a device it does not know
  // yet are refused.
  var registering = "";
  var rename = function (url, body) {
    if (typeof body !== "string" || body.charAt(0) !== "{") return body;
    var path = String(url).split("?")[0];
    if (!/\/track-playback\/v1\/devices$/.test(path)) return body;
    try {
      var json = JSON.parse(body);
      var device = json && json.device;
      if (!device) return body;
      if (device.device_id) registering = device.device_id;
      var changed = false;
      if (typeof device.name === "string" && device.name !== DEVICE_NAME) {
        device.name = DEVICE_NAME;
        changed = true;
      }
      var caps = device.capabilities;
      if (caps && typeof caps === "object") {
        if (caps.change_volume !== false) {
          caps.change_volume = false;
          changed = true;
        }
        log("device registered without volume control (" + Object.keys(caps).join(",") + ")");
      }
      if (changed) return JSON.stringify(json);
    } catch (e) { /* the body is left unchanged */ }
    return body;
  };

  // A track-playback reply carries the player's queue ("state_machine"). Whether an advertisement
  // item is active or still reachable in it is reported to the host.
  var AD_HINT = /"AD"|spotify:(?:ad|interruption):|"is_advertisement"\s*:\s*"?true|"ad_id"\s*:\s*"[^"]|"track_provider"\s*:\s*"ad"/;

  var stateNumber = function (value) {
    var n = typeof value === "number" ? value : parseInt(value, 10);
    return isNaN(n) ? null : n;
  };

  // A track of the state machine that is an advertisement item: content_type "AD", provider "ad",
  // a spotify:ad: or spotify:interruption: uri (the player treats both alike), or metadata that marks
  // it (is_advertisement true, an ad_id). A song whose title merely contains "ad" is not one.
  var AD_URI = /^spotify:(?:ad|interruption):/;
  var isAdTrack = function (track) {
    if (!track || typeof track !== "object") return false;
    if (track.content_type === "AD" || track.provider === "ad") return true;
    if (AD_URI.test(track.uri || "")) return true;
    var meta = track.metadata;
    if (!meta || typeof meta !== "object") return false;
    if (String(meta.is_advertisement).toLowerCase() === "true") return true;
    if (AD_URI.test(meta.uri || "")) return true;
    return typeof meta.ad_id === "string" && meta.ad_id.trim() !== "";
  };

  var isAdStateIn = function (states, tracks, i) {
    if (i === null || i === undefined || i < 0 || i >= states.length) return false;
    var state = states[i];
    if (!state || typeof state !== "object") return false;
    if (state.track_provider === "ad") return true;
    var t = stateNumber(state.track);
    return t !== null && t >= 0 && t < tracks.length && isAdTrack(tracks[t]);
  };

  // ---- queue -----------------------------------------------------------------------------

  // Spotify describes the player's queue as a state machine: states that each name a track, and
  // transitions between them ("advance" when a track ends, "skip_next", "show_next" for the list of
  // songs shown). The player asks for a track's audio when a transition or the current state leads to
  // it, so an advertisement item that nothing leads to is never requested.

  var targetOf = function (way) { return way && typeof way === "object" ? stateNumber(way.state_index) : null; };
  // How many advertisement items in a row are followed to the song behind them.
  var LONGEST_BREAK = 8;

  // Follows the advertisement states from index i. way leads to the first song behind them, or is null
  // when the queue ends before it; last is the index of the last advertisement state seen.
  var behindAds = function (states, tracks, i) {
    var last = i;
    for (var step = 0; step < LONGEST_BREAK; step++) {
      var ways = (states[last] && states[last].transitions) || {};
      var way = ways.advance || ways.skip_next;
      var next = targetOf(way);
      if (next === null || next < 0 || next >= states.length || next === last) break;
      if (!isAdStateIn(states, tracks, next)) return { way: way, last: last };
      last = next;
    }
    return { way: null, last: last };
  };

  // Points the transitions of every song state in machine that lead to an advertisement item to the
  // song behind it. When the queue ends before that song, the song state is left without a next one:
  // the player stops there, and Spotishit starts its next song on the page as it does at the end of a
  // list. The advertisement states themselves stay, because Spotify numbers the states. Returns how
  // many states were changed.
  var rewriteMachine = function (machine) {
    var tracks = machine && machine.tracks;
    var states = machine && machine.states;
    if (!Array.isArray(tracks) || !Array.isArray(states)) return 0;
    var changed = 0;
    for (var i = 0; i < states.length; i++) {
      var ways = states[i] && typeof states[i] === "object" && states[i].transitions;
      if (!ways || isAdStateIn(states, tracks, i)) continue;
      var before = changed;
      ["skip_next", "show_next", "advance"].forEach(function (name) {
        var target = targetOf(ways[name]);
        if (target === null || !isAdStateIn(states, tracks, target)) return;
        var way = behindAds(states, tracks, target).way;
        // The rule for "advance" is adapted from Revera's bridge/AdBlock.kt (caruno-git/Revera,
        // GPL-3.0): without a song behind the item, what follows a skip follows the end as well.
        if (!way && name === "advance") {
          way = [ways.skip_next, ways.show_next].filter(function (other) {
            var index = targetOf(other);
            return index !== null && index >= 0 && index < states.length && !isAdStateIn(states, tracks, index);
          })[0] || null;
        }
        if (way) ways[name] = way; else delete ways[name];
        changed = before + 1;
      });
    }
    return changed;
  };

  // The newest track-playback request of the page: where its device reports states, with which
  // headers, and the number of its last report (or the one Spotify gave at the registration). Needed by
  // songsBehind, whose own report repeats that number, so the page's count stays in step.
  var reporting = { url: "", headers: null, seq: 0 };
  var noteReporting = function (url, headers, body) {
    var found = /^(.*\/track-playback\/v1\/devices)(?:\/([^/?]+))?/.exec(String(url));
    if (!found) return;
    if (headers) reporting.headers = headers;
    try {
      var json = typeof body === "string" && body.charAt(0) === "{" ? JSON.parse(body) : null;
      var id = found[2] || (json && json.device && json.device.device_id);
      if (id) reporting.url = found[1] + "/" + id + "/state";
      var seq = json && (json.seq_num || (json.seq_nums && json.seq_nums[json.seq_nums.length - 1]));
      if (seq) reporting.seq = seq;
    } catch (e) { /* the last known values stay */ }
  };

  // Asks Spotify for the part of the queue behind the advertisement state at index i, with the report
  // the player sends when it comes to a state. Resolves to the new machine and the index of the
  // first song in it, or to null when there is none or no answer came in time.
  var ANSWER_MS = 2500;
  var songsBehind = function (machine, i, breaks) {
    var state = machine.states[i];
    if (!reporting.url || !reporting.headers || !reporting.seq || !state || !state.state_id) return Promise.resolve(null);
    var report = {
      seq_num: reporting.seq,
      state_ref: { state_machine_id: machine.state_machine_id, state_id: state.state_id, paused: false },
      sub_state: { playback_speed: 1, position: 0, duration: 0, media_type: "AUDIO", bitrate: 160000 },
      previous_position: 0,
      debug_source: "before_track_load"
    };
    var answer = ownFetch.call(window, reporting.url, {
      method: "PUT", headers: reporting.headers, body: JSON.stringify(report)
    }).then(function (response) {
      if (!response || !response.ok) { log("the queue behind the advertisement item: HTTP " + (response && response.status)); return null; }
      return response.text().then(function (text) {
        var next = (JSON.parse(text) || {}).state_machine;
        if (!next || !Array.isArray(next.states) || !Array.isArray(next.tracks)) return null;
        var at = next.states.findIndex(function (s) { return s && s.state_id === state.state_id; });
        if (at < 0) return null;
        var behind = behindAds(next.states, next.tracks, at);
        if (behind.way) return { machine: next, way: behind.way };
        return behind.last !== at && breaks < 3 ? songsBehind(next, behind.last, breaks + 1) : null;
      });
    }).catch(function () { return null; });
    return Promise.race([answer, new Promise(function (resolve) { setTimeout(function () { resolve(null); }, ANSWER_MS); })]);
  };

  // Songs that were started in place of an advertisement item lately, with the times. When Spotify
  // names an item before the same song again and again, it insists on it: the item is then let through,
  // so that the song is not started without end.
  var placed = [];
  var INSISTS = 4;
  var INSISTS_MS = 30000;
  var insists = function (uri) {
    var now = Date.now();
    placed = placed.filter(function (one) { return now - one.at < INSISTS_MS; });
    placed.push({ uri: uri, at: now });
    return placed.filter(function (one) { return one.uri === uri; }).length > INSISTS;
  };

  // Changes a replace_state command, with which Spotify places the player on a state of a queue: the
  // queue as in rewriteMachine, and a current state that is an advertisement item becomes the song
  // behind it. The player then starts that song and reports it, as after a skip. Returns whether the
  // command was changed, or a promise of it when the song has to be asked for first.
  var changeCommand = function (command) {
    var machine = command && command.type === "replace_state" ? command.state_machine : null;
    var ref = command && command.state_ref;
    if (!shortAds || !machine || !Array.isArray(machine.tracks) || !Array.isArray(machine.states)) return false;
    var place = function (next, way) {
      var state = next.states[targetOf(way)];
      var track = next.tracks[stateNumber(state && state.track)];
      var uri = (track && track.metadata && track.metadata.uri) || "";
      if (insists(uri)) {
        log("Spotify insists on the advertisement item before " + uri);
        return rewriteMachine(machine) > 0;
      }
      command.state_machine = next;
      command.state_ref = Object.assign({}, ref, { state_index: targetOf(way) });
      // The position belonged to the item; the song's state names its own.
      delete command.seek_to;
      rewriteMachine(next);
      log("advertisement item left out: the page starts with " + uri);
      return true;
    };
    var current = ref && typeof ref === "object" ? stateNumber(ref.state_index) : null;
    if (current === null || !isAdStateIn(machine.states, machine.tracks, current)) {
      var changed = rewriteMachine(machine);
      if (changed) log("advertisement item left out of the player's queue (" + changed + ")");
      return changed > 0;
    }
    var behind = behindAds(machine.states, machine.tracks, current);
    if (behind.way) return place(machine, behind.way);
    log("the queue ends with an advertisement item: asked for the song behind it");
    return songsBehind(machine, behind.last, 1).then(function (found) {
      if (found) return place(found.machine, found.way);
      log("no song behind the advertisement item: it plays muted");
      return rewriteMachine(machine) > 0;
    });
  };

  // The text of a track-playback reply without its advertisement items: the queue of a state report,
  // and the commands Spotify answers with when the page turned a state down (state_conflict).
  // Returns the text unchanged when nothing applies or the reply cannot be read, or a promise.
  var withoutAds = function (text) {
    if (!shortAds || typeof text !== "string" || text.indexOf('"state_machine"') < 0 || !AD_HINT.test(text)) return text;
    try {
      var root = JSON.parse(text);
      var changed = rewriteMachine(root && root.state_machine);
      if (changed) log("advertisement item left out of the player's queue (" + changed + ")");
      var commands = (root && Array.isArray(root.commands) ? root.commands : []).map(changeCommand);
      return Promise.all(commands).then(function (results) {
        ((root && root.commands) || []).forEach(notePlace);
        return changed || results.some(Boolean) ? JSON.stringify(root) : text;
      }).catch(function () { return text; });
    } catch (e) {
      return text;
    }
  };

  // Whether the queue in text currently sits on an advertisement item or still advances into one.
  // Advertisement entries that withoutAds already unlinked from song transitions return false, so
  // PageAdFilter keeps declining third-party advertising hosts during normal song playback.
  var hasScheduledAd = function (text) {
    if (typeof text !== "string" || text.indexOf('"state_machine"') < 0 || !AD_HINT.test(text)) return false;
    try {
      var root = JSON.parse(text);
      var machine = root && root.state_machine;
      var tracks = machine && machine.tracks;
      var states = machine && machine.states;
      if (!Array.isArray(tracks) || !Array.isArray(states)) return false;
      var isAdAt = function (i) { return isAdStateIn(states, tracks, i); };
      var ref = root.updated_state_ref || root.state_ref;
      var current = ref && typeof ref === "object" ? stateNumber(ref.state_index) : null;
      if (current !== null && current >= 0 && current < states.length) {
        if (isAdAt(current)) return true;
        var ways = states[current] && states[current].transitions;
        var advance = ways && ways.advance ? stateNumber(ways.advance.state_index) : null;
        return advance !== null && isAdAt(advance);
      }
      for (var i = 0; i < states.length; i++) {
        if (isAdAt(i)) continue;
        var w = states[i] && states[i].transitions;
        var adv = w && w.advance ? stateNumber(w.advance.state_index) : null;
        if (adv !== null && isAdAt(adv)) return true;
      }
      return states.length > 0 && isAdAt(0);
    } catch (e) {
      return true;
    }
  };

  // Gives the page a track-playback reply whose state machine withoutAds changed. Headers that
  // describe the original body's length or encoding are not copied to the new body.
  var replyWithoutAds = function (result) {
    return result.then(function (response) {
      if (!shortAds || !response || !response.ok) return response;
      var original = "";
      return response.clone().text().then(function (text) {
        original = text;
        return withoutAds(text);
      }).then(function (changed) {
        if (changed === original) return response;
        var headers = new Headers();
        response.headers.forEach(function (value, name) {
          var key = name.toLowerCase();
          if (key !== "content-length" && key !== "content-encoding") headers.append(name, value);
        });
        return new Response(changed, { status: response.status, statusText: response.statusText, headers: headers });
      }).catch(function () { return response; });
    });
  };
  var queueAd = null;
  var reportQueueAd = function (ad) {
    if (ad === queueAd) return;
    queueAd = ad;
    post({ t: "queue", ad: ad });
  };
  var watchQueue = function (result) {
    result.then(function (response) {
      if (!response || !response.ok) return;
      return response.clone().text().then(function (text) {
        if (typeof text !== "string" || text.indexOf('"state_machine"') < 0) return;
        reportQueueAd(hasScheduledAd(text));
      });
    }).catch(function () {});
  };

  var ownFetch = window.fetch;
  try {
    window.fetch = function (input, init) {
      try {
        var url = typeof input === "string" ? input : (input && input.url) || "";
        var method = (init && init.method) || (input && input.method) || "GET";
        var registration = false;
        if (init && String(method).toUpperCase() === "POST" && init.body) {
          registering = "";
          var changed = rename(url, init.body);
          registration = registering !== "";
          if (changed !== init.body) init = Object.assign({}, init, { body: changed });
        }
        noteReporting(url, (init && init.headers) || (input && input.headers), init && init.body);
      } catch (e) { /* sent as the page asked */ }
      var result = ownFetch.call(this, input, init);
      if (/\/track-playback\//.test(String(url))) result = replyWithoutAds(result);
      if (/\/track-playback\/v1\/devices\/[^/?]+\/state(\?|$)/.test(String(url))) watchQueue(result);
      if (registration) {
        var id = registering;
        result.then(function (response) {
          if (!response || !response.ok) return null;
          reportDevice(id, DEVICE_NAME);
          return response.clone().json().then(function (reply) {
            if (reply.initial_seq_num) reporting.seq = Number(reply.initial_seq_num);
          });
        }).catch(function () {});
      }
      return result;
    };
  } catch (e) { log("fetch wrapper not installed: " + e); }

  // ---- Spotify Connect commands ---------------------------------------------------------

  // Player commands reach the page over its dealer WebSocket: Spotify Connect commands and the
  // track-playback states Spotify sends for a start and after each change made on another device.
  // Reads such a message; null for any other. put writes the command back into its text.
  var trackCommand = function (text) {
    var root = JSON.parse(text);
    if (!root || String(root.uri || "").indexOf("hm://track-playback/v1/command") !== 0) return null;
    var first = Array.isArray(root.payloads) ? root.payloads[0] : null;
    if (first && typeof first === "object") {
      return { command: first, put: function () { return JSON.stringify(root); } };
    }
    if (typeof first !== "string") return null;
    var raw = atob(first);
    if (!raw || raw.charCodeAt(0) === 0x1f) return null;
    // The payload is UTF-8, which atob gives as one character per byte.
    var command = JSON.parse(decodeURIComponent(escape(raw)));
    return {
      command: command,
      put: function () {
        root.payloads[0] = btoa(unescape(encodeURIComponent(JSON.stringify(command))));
        return JSON.stringify(root);
      }
    };
  };

  // Notes whether the state the player is placed on, or the one after it, is an advertisement item.
  // An item starts at AD_RATE from its first play.
  var notePlace = function (command) {
    var machine = command.state_machine;
    if (command.type !== "replace_state" || !machine || !Array.isArray(machine.tracks) || !Array.isArray(machine.states)) return;
    var current = command.state_ref ? stateNumber(command.state_ref.state_index) : null;
    var onAd = isAdStateIn(machine.states, machine.tracks, current);
    var ways = current !== null && machine.states[current] && machine.states[current].transitions;
    setAdNow(onAd);
    reportQueueAd(onAd || isAdStateIn(machine.states, machine.tracks, ways ? targetOf(ways.advance) : null));
  };

  // The text of a pushed track-playback state as the page gets it, or a promise of it.
  var pushedState = function (text) {
    try {
      var read = trackCommand(text);
      if (!read) return text;
      var finish = function (changed) {
        notePlace(read.command);
        return changed ? read.put() : text;
      };
      var changed = changeCommand(read.command);
      return changed && typeof changed.then === "function"
        ? changed.then(finish).catch(function () { return text; }) : finish(changed);
    } catch (e) {
      return text;
    }
  };

  // Reads the dealer's messages before the player does. A state whose song has to be asked for first is
  // kept until the answer is there, and the messages after it wait as well, so their order stays.
  var watchDealer = function (socket) {
    var waiting = null;
    var given = false;
    var isState = function (text) { return text.indexOf("hm://track-playback/v1/command") >= 0; };
    var tell = function (text) {
      if (isState(text) || text.indexOf("hm://connect-state/v1/player/command") >= 0) post({ t: "command", text: text });
    };
    var give = function (text) {
      tell(text);
      given = true;
      try { socket.dispatchEvent(new MessageEvent("message", { data: text })); } finally { given = false; }
    };
    var goOn = function () {
      while (waiting.length) {
        var text = waiting.shift();
        var next = isState(text) ? pushedState(text) : text;
        if (typeof next !== "string") { next.then(give).then(goOn, goOn); return; }
        give(next);
      }
      waiting = null;
    };
    socket.addEventListener("message", function (event) {
      var text = event && event.data;
      if (given || typeof text !== "string") return;
      if (waiting) {
        event.stopImmediatePropagation();
        waiting.push(text);
        return;
      }
      var next = isState(text) ? pushedState(text) : text;
      if (typeof next !== "string") {
        event.stopImmediatePropagation();
        waiting = [];
        next.then(give).then(goOn, goOn);
        return;
      }
      if (next !== text) Object.defineProperty(event, "data", { configurable: true, value: next });
      tell(next);
    }, true);
  };

  try {
    var OwnSocket = window.WebSocket;
    var Watched = function (url, protocols) {
      var socket = protocols === undefined ? new OwnSocket(url) : new OwnSocket(url, protocols);
      if (/dealer/.test(String(url))) watchDealer(socket);
      return socket;
    };
    Watched.prototype = OwnSocket.prototype;
    ["CONNECTING", "OPEN", "CLOSING", "CLOSED"].forEach(function (k) { Watched[k] = OwnSocket[k]; });
    window.WebSocket = Watched;
  } catch (e) { log("socket observer not installed: " + e); }

  // ---- page player ----------------------------------------------------------------------

  var services = null;

  // Where the interface is built, the Web Player's registry of services is read from its React tree.
  var findRegistry = function () {
    var root = document.getElementById("main") || document.body;
    if (!root) return null;
    var nodes = [root].concat(Array.prototype.slice.call(root.querySelectorAll("*"), 0, 400));
    for (var i = 0; i < nodes.length; i++) {
      var key = Object.keys(nodes[i]).find(function (k) { return k.indexOf("__reactContainer$") === 0; });
      if (!key) continue;
      var stack = [nodes[i][key]];
      var steps = 0;
      while (stack.length && steps++ < 20000) {
        var fiber = stack.pop();
        var value = fiber && fiber.memoizedProps && fiber.memoizedProps.value;
        if (value && typeof value === "object" && typeof value.getRegistry === "function") return value.getRegistry();
        if (fiber && fiber.sibling) stack.push(fiber.sibling);
        if (fiber && fiber.child) stack.push(fiber.child);
      }
    }
    return null;
  };

  var resolve = function () {
    var get = service;
    if (!interfaceHeld) {
      var shown = findRegistry();
      if (!shown || !shown._map) return null;
      get = function (name) { try { return shown.resolve(Symbol.for(name)); } catch (e) { return null; } };
    }
    var player = get("PlayerAPI");
    if (!player || typeof player.getState !== "function") return null;
    return { player: player, devices: get("ConnectDevicesAPI"), sdk: get("PlayerSDK") };
  };

  var isAd = function (item) {
    return !!item && (item.type === "ad" || AD_URI.test(item.uri || "") || item.provider === "ad" ||
      !!item.advertiser ||
      !!(item.metadata && (item.metadata.is_advertisement === "true" || item.metadata.is_advertisement === true ||
        (typeof item.metadata.ad_id === "string" && item.metadata.ad_id.trim() !== ""))));
  };

  var localActive = null;
  // Reads whether this page is Spotify Connect's active device. The answer arrives
  // asynchronously; the returned promise settles once localActive holds it.
  var readActive = function () {
    if (!services || !services.devices || typeof services.devices.getDevices !== "function") return Promise.resolve();
    return Promise.resolve(services.devices.getDevices()).then(function (list) {
      var me = (list || []).find(function (d) { return d && d.isLocal; });
      if (!me) return;
      localActive = !!me.isActive;
      // A fallback for a registration that was not seen: the device list names it later.
      if (me.id && Date.now() - started > 15000) reportDevice(me.id, me.name);
    }).catch(function () {});
  };

  var lastJson = "";
  var pushState = function (force) {
    if (!services) return;
    var s = null;
    try { s = services.player.getState(); } catch (e) { return; }
    if (!s) return;
    var item = s.item || null;
    setAdNow(isAd(item));
    var state = {
      t: "state",
      uri: item ? item.uri : null,
      ad: isAd(item),
      paused: !!s.isPaused,
      buffering: !!s.isBuffering,
      positionMs: Number(s.positionAsOfTimestamp) || 0,
      timestamp: Number(s.timestamp) || Date.now(),
      durationMs: Number(s.duration) || 0,
      active: localActive,
      // repeat: 0 off, 1 the list, 2 one song.
      shuffle: !!s.shuffle,
      repeat: Number(s.repeat) || 0
    };
    var json = JSON.stringify([state.uri, state.ad, state.paused, state.buffering, state.positionMs, state.durationMs, state.active,
      state.shuffle, state.repeat]);
    if (!force && json === lastJson) return;
    lastJson = json;
    post(state);
  };

  // Sends the player state once the active device has been read again, so that a state never
  // carries the reading from before a start or a takeover. When the device list does not answer
  // within 400 ms the state is sent with the last reading.
  var refresh = function (force) {
    var sent = false;
    var send = function () {
      if (sent) return;
      sent = true;
      pushState(force);
    };
    readActive().then(send, send);
    setTimeout(send, 400);
  };

  // The player's controls act on the account's active device. These commands are meant for this
  // page only, so they are left out while another device is the active one.
  var here = function (name, run) {
    return readActive().then(function () {
      if (localActive === false) { log(name + " left out: another device is active"); return null; }
      return run();
    });
  };

  var commands = {
    pause: function () { return here("pause", function () { return services.player.pause(); }); },
    resume: function () { return here("resume", function () { return services.player.resume(); }); },
    seek: function (a) { return here("seek", function () { return services.player.seekTo(Number(a.positionMs) || 0); }); },
    shuffle: function (a) { return here("shuffle", function () { return services.player.setShuffle(!!a.on); }); },
    repeat: function (a) { return here("repeat", function () { return services.player.setRepeat(Number(a.mode) || 0); }); },
    // The page streams at its lowest quality: its audio is never heard.
    lowQuality: function () {
      var harmony = services.sdk && services.sdk.harmony;
      var target = [harmony && harmony._streamer, harmony].find(function (t) { return t && typeof t.setMediaPlaybackQuality === "function"; });
      return target ? target.setMediaPlaybackQuality({ audio: "low" }) : null;
    },
    state: function () { refresh(true); return true; },
    adMode: function (a) {
      shortAds = !!a.on;
      refreshRates();
      return true;
    },
    rate: function (a) {
      var value = Number(a.rate);
      musicRate = value >= 0.5 && value <= 2 ? value : 1;
      refreshRates();
      log("songs play at " + musicRate + "x");
      return true;
    }
  };

  window.__spPlayCount = {
    run: function (a) {
      if (!services || !a || !commands[a.cmd]) return false;
      try {
        Promise.resolve(commands[a.cmd](a)).catch(function (e) { log(a.cmd + " failed: " + (e && e.message || e)); });
      } catch (e) { log(a.cmd + " failed: " + e); }
      return true;
    }
  };

  var started = Date.now();
  var boot = function () {
    if (services) return;
    if (!document.body) { setTimeout(boot, 250); return; }
    services = resolve();
    if (!services) {
      if (Date.now() - started < 90000) setTimeout(boot, 500);
      else post({ t: "error", m: "player services not found" });
      return;
    }
    try {
      var events = services.player.getEvents && services.player.getEvents();
      if (events && typeof events.addListener === "function") {
        events.addListener("update", function () {
          try {
            var nowState = services.player.getState();
            if (nowState) setAdNow(isAd(nowState.item || null));
          } catch (e) {}
          refresh(false);
        });
      }
    } catch (e) { /* polled below */ }
    post({ t: "ready" });
    refresh(true);
    // Every 2 s the active device is read again and a changed state is sent. While an
    // advertisement item shows, its state is sent every time so the host can tell how long the
    // item has held the page.
    setInterval(function () { refresh(adNow); }, 2000);
  };
  if (document.readyState === "loading") document.addEventListener("DOMContentLoaded", boot);
  else boot();
})();
