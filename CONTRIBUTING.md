# Contributing to ClipSqueeze

Thanks for helping! A few things to know first.

- **Bugs and ideas:** open an issue. For bugs, include your phone model, Android version and the video's resolution and format if you can.
- **Branches:** open pull requests against `development`. `main` only gets tested releases.
- **Checks:** `./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease` must pass. CI runs the same command. See [BUILDING.md](BUILDING.md) for setup.
- **Keep it private:** the app has no internet permission and must stay that way. No analytics, ads or network libraries.
- **Design:** the main button and the controls you use most stay at the bottom of the screen and don't move during a run. Colours come from the system (Material You), not a fixed palette. [AGENTS.md](AGENTS.md) lists these rules and the known traps.
- **Licence:** contributions are accepted under the project's licence (GPL-3.0-or-later). Third-party code must be GPL-compatible.
- **Security issues:** please report them privately, see [SECURITY.md](SECURITY.md).
