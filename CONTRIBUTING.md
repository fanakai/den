# Contributing

Thank you for helping. There are three ways in, from the easiest.

## A recipe from your phone

The router is only as good as the recipes it follows, and each recipe is measured on a real phone. If your phone's chip has no recipe in [recipes/](recipes/), or its numbers look wrong for your phone, you can measure it:

1. Build the Den app (`./gradlew :apps:den:assembleRelease`; there is no published release yet), install it and download the models to measure (Qwen3 0.6B and 1.7B are enough).
2. Keep the phone plugged in, the screen on and the app in front, then tap **Benchmark** next to the model, under Benchmark in the Den app.
3. Tap **Open pull request** (a chip without a recipe) or **Send as issue** (a chip that has one). Both open GitHub with the result filled in.

With a clone, put the file in `recipes/` and run `./gradlew :core:jvmTest -Pden.writeTable` to update the tables in both READMEs. A recipe holds only numbers measured on that phone, with the date and the protocol; [recipes/README.md](recipes/README.md) explains the format.

## A bug report

Open an issue with the phone, the Android version, the Den app version, what you did, what you expected and what happened. **Prepare diagnostics** in the Den app makes a file with the phone, the recorded failures, recent speeds and the Den log, to attach to the issue. It holds no prompt or reply text, and leaves the phone only if you share it. Security problems go through [SECURITY.md](SECURITY.md), not a public issue.

## Code

1. Find or open an issue first, so we agree on the change before you write it.
2. One issue, one branch, one pull request. The PR description says `Closes #<issue>`, what it changes, why, how it was tested (on which phone, with which numbers) and what it does not cover.
3. `./gradlew build` must pass, as CI runs it on every pull request.

[AGENTS.md](AGENTS.md) holds the build steps, the checks CI makes (the public API files, the recipe tables) and the rules of the code, for people and coding agents alike. The ones that most often stop a PR:

- `core/` stays multiplatform: no `java.*` in `commonMain`.
- No model files in the repository.
- AIDL methods are added at the end of the interface, with `IDenService.version()` raised.
- No estimated or copied numbers in a recipe or a doc.

## Licence

Den is under the [Apache License 2.0](LICENSE). By opening a pull request you agree that your contribution is under the same licence (section 5 of the licence). There is no CLA and no sign-off line to add.

The name and the logo are not covered by the licence: see [TRADEMARKS.md](TRADEMARKS.md).

## Conduct

Everyone taking part follows the [Code of Conduct](CODE_OF_CONDUCT.md).
