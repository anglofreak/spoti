libusb in Spotishit
===================

Spotishit's "USB DAC (direct driver)" output sends music to a USB audio device through libusb.

  libspotdac.so (part; lib/arm64-v8a and lib/armeabi-v7a in the APK)
      libusb 1.0.27 (https://libusb.info), unchanged except that its log messages are switched off
      in config.h. GNU Lesser General Public License version 2.1 or later: COPYING.txt.
      Its authors are listed in AUTHORS.txt.

  libspotdac.so (part)
      The USB audio output (android/app/src/main/cpp/dac/usb_output.c, packet_clock.h) and the
      built-in DAC output (built_in_output.c) are adapted from BitChord, whose versions are adapted
      from Mornye, Copyright 2026 zarzet, GNU Lesser General Public License version 3 only:
      ../ffmpeg/LGPL-3.0.txt and ../ffmpeg/GPL-3.0.txt.

Corresponding source
--------------------

  libusb-1.0.27.tar.bz2   https://github.com/libusb/libusb/releases/tag/v1.0.27
                          SHA-256 ffaa41d741a8a3bee244ac8e54a72ea05bf2879663c098c82fc5757853441575

android/tools/usb/build.sh builds the library from that archive and the files above. The archive is
published together with each Spotishit release, so that anyone who receives the app can rebuild the
library, change it and replace the copy in the app. Nothing in Spotishit's terms restricts modifying
this library or reverse engineering the app to debug such modifications.
