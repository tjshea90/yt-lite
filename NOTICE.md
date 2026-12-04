# Notice

YT Lite is a modified copy of **TubeHaus** by biolend83 — <https://github.com/biolend83/tubehaus>, branch `android-app`
(imported at commit `e0d7d8cfd737023e69a2079461508bc83ff09c17`, the first commit of this repository, which was called tubehaus-go until it became YT Lite).
TubeHaus is licensed under the GNU General Public License v3.0 (see `LICENSE`); so is this derivative.

The changes made here (a smaller build for low-RAM 32-bit Android Go tablets, YouTube account sign-in, a default-quality setting, removal of the server sync, the updater and other unused platforms and features, switchable SponsorBlock / DeArrow / Return YouTube Dislike / LRCLIB integrations, the rename) are listed in `git log`, `HANDOFF.md` (the older history in `docs/history/`) and `AUDIT.md`. This project is not affiliated with,
endorsed by or sponsored by the TubeHaus author, YouTube or Google. "YouTube" is a trademark of Google LLC.

Third-party components keep their own licences: yt-dlp's EJS solver in `common/ejs` (Unlicense; it bundles meriyah, ISC, and astring, MIT — see the header of
`yt.solver.lib.min.js`) and the libraries Gradle downloads (Apache-2.0 and MIT: Jetpack Compose, Media3, OkHttp, Okio, Coil, Kotlin, kotlinx, quickjs-kt).
