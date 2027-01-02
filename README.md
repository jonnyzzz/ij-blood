# Blood Language

<a href="https://buy.stripe.com/00wbJ29Z91v6fWd7ZnaZi0d"><img align="right" src="docs/coffee.svg" alt="Treat me to a coffee" height="20"></a> [![Build](https://github.com/jonnyzzz/ij-blood/actions/workflows/build.yml/badge.svg)](https://github.com/jonnyzzz/ij-blood/actions/workflows/build.yml)

**Blood Language** is a plugin for **IntelliJ IDEA**, **Android Studio** and other IntelliJ-based IDEs. It supports
[Blood](https://blood-lang.org), a systems language with typed failures, services and contracts.

It is an unofficial community plugin by Eugene Petrenko, [jonnyzzz.com](https://jonnyzzz.com), and isn't affiliated with
or endorsed by [Anomaly](https://github.com/anomalyco/blood) or JetBrains.
[Sponsor it on GitHub](https://github.com/sponsors/jonnyzzz), or see [other ways to support it](https://jonnyzzz.com/support).

**The plugin in 30 seconds**, also [as a sharper video](docs/screenshots/video.mp4), or [in a minute on YouTube](https://youtu.be/CSk2-cTvmlk) with captions:

![A recording: completion of a struct's members, documentation, Go to Declaration, an error of the compiler, and a test that runs](docs/screenshots/video.gif)

## Install

1. Install [**Blood Language** from JetBrains Marketplace](https://plugins.jetbrains.com/plugin/37676-blood-language): in the IDE, open
   **Settings | Plugins | Marketplace**, and search for `Blood Language`. The plugin needs an IDE of version 2026.2 or later.
2. [Install Blood](https://github.com/anomalyco/blood#readme) for the compiler's errors, the standard library, and to run code. The plugin takes
   `blood` from your `PATH`, or else from where its installer puts it. You can choose another one in **Settings | Languages & Frameworks | Blood**.

**The newest builds are in the [releases on GitHub](https://github.com/jonnyzzz/ij-blood/releases/latest).** A new version usually takes up to two
business days to appear in JetBrains Marketplace. To install a build from GitHub, download `ij-blood-<version>.zip`, and choose it in
**Settings | Plugins | ⚙ | Install Plugin from Disk...**. [RELEASE_NOTES.md](RELEASE_NOTES.md) says what is new.

Or get an IDE that already has the plugin: [Ratchet IDE](https://ratchet-ide.dev), our experimental, free IntelliJ-based IDE with no AI inside.
It is a preview, not signed, and may come with an older version of the plugin.

## Features

**Reading code**

- Syntax highlighting, with color settings, also for code inside of strings, such as `"${total(line)}"`. `needs` and `fails` have a color of their own
- Go to Declaration, Go to Implementation, Find Usages, Go to Class and Go to Symbol
- From a service to what provides it: its layers, bundles, and each `provide`. Use the icon at `needs`, or **Navigate | Related Symbol** at any usage
- Call Hierarchy: who calls a function, and what it calls
- Quick documentation, with the signature, the contract and the `///` comments
- The standard library of the Blood that you have installed, to navigate to, complete and read
- Usage counts next to functions and types, such as `3 usages`. A click lists them
- The types of variables in gray, where the code doesn't say them. **Settings | Editor | Inlay Hints** turns them off
- The structure view, breadcrumbs and folding

**Writing code**

- Completion of what Blood takes at that place: only services in `needs`, only errors in `fails`, only types behind a `:`, and behind a `.`
  what the value, the type or the namespace has. In `needs` and `fails`, what the function uses comes first, then what most code has there
- Templates: `.let`, `.match`, `.if`, `.for`, `.try`, `.return` and `.not` behind an expression, and `main`, `pfn`, `tst`, `iter` and `fori`, each with Tab
- The parameters of a function while you type its arguments
- Indents for new lines, comments that go on after Enter, closing quotes, bracket matching and line comments
- **New | Blood File**, which starts with the namespace, and **New Project | Blood**, for a program, a library or a workspace, made by `blood new`

**Errors and fixes**

- The compiler's errors in the editor, while you type and each time a file is opened or saved
- The warnings of `blood lint`, with fixes for the simple ones. They appear once the file has no errors
- A fix for each service that `needs` lacks and each error that `fails` lacks, at the line where it comes from
- Fixes for other errors, each for only that one: missing arms of a `match`, a missing field, missing functions of an `impl`, an unknown name, a number of
  another type, a value that has to be moved or cloned, and an error to handle with `try` and `catch`
- The reason above the code if Blood can't check it, such as a mistake in `package.blood` or a version that isn't installed

**Changing code**

- Rename, also for a function of a trait or a service together with all that implement it, and a warning if the new name is taken or would mean
  something else
- Implement Trait on a struct or an enum, which writes the `impl` in the same file or in a new one
- Introduce Variable and Extract Function, which say why if they can't keep what the code does. A new function gets the parameters, results, `needs` and
  `fails` it takes
- Change Signature, which adds, removes, reorders and renames parameters, also in calls and implementations
- Safe Delete, which shows a declaration's usages first if there are any

**Running code, and packages**

- Icons in the gutter that run a `main` function, a test, or all tests of a file, and show which tests passed. A gray check mark is for a test that Blood
  took from its cache, since it passed before with the same code
- The results of tests as a tree, which leads to the code, compares the two sides of a failed `==`, and can rerun the failed ones
- Links in the output that lead to the code
- Completion in `package.blood` and `workspace.blood`, with Blood's own packages and the access they need, and a menu that runs `blood pkg lock` and others

**Debugging**

- Breakpoints, steps, the stack and variables for `blood run`, on macOS and Linux. Click in the gutter to set a breakpoint, then choose **Debug** in the
  menu of the icon next to `main`. The plugin builds the program with `blood build --dev --symbols` for that
- A stop where Blood traps, such as at a division by zero, and at other crashes
- This needs the plugin [Hexana](https://plugins.jetbrains.com/plugin/29090) in a version after 0.22, which has the debugger. Hexana needs the plugin
  MCP Server, a restart of the IDE, and `lldb-dap`: on macOS from Xcode or its Command Line Tools (`xcode-select --install`), on Linux from the package `lldb`
- As long as debugging isn't set up, **Set Up Blood Debugging…** in the same menu and in Find Action says what is missing. **Hide This Entry** hides it for good, and
  **Settings | Languages & Frameworks | Blood | Show how to set up debugging** brings it back. In a project that you don't trust, it isn't there. With a
  usable Hexana it isn't there either, also without `lldb-dap`: then **Debug** says what is missing

### Limits

- The plugin finds names by scopes, namespaces and simple types, and doesn't infer types as the compiler does. So a member may lead to several
  places or to none. In Blood's own packages, 98% of them lead to exactly one.
- After you install another version of Blood, the plugin reads its standard library once, which may take half a minute. Until then, names from it
  have no completion, and some fixes are missing.
- While you type, the compiler checks a copy of the package or the workspace, which the plugin keeps in the IDE's caches. If that takes over
  3 seconds or there is more than 200 MB to copy, the errors are those of the saved file. You can turn this off in the settings.
- To check a file, the plugin runs `blood check`. Before version 0.0.23, Blood keeps its data for that in a folder `.blood` in your project
  ([#5](https://github.com/jonnyzzz/ij-blood/issues/5)). Update Blood, or add the folder to your `.gitignore`. Checks run only in projects that
  you trust, and you can turn them off in the settings.
- Extract Function refuses code whose types it doesn't know for sure, and code that leaves the function with `return`. Write the type
  at the `let`, or select less.
- Blood has no formatter yet, so there is no Reformat Code ([#1](https://github.com/jonnyzzz/ij-blood/issues/1)).
- The results of tests appear when all of them have ended, since Blood reports none before that ([anomalyco/blood#5811](https://github.com/anomalyco/blood/issues/5811)).

While debugging:

- **Values can be wrong**, and nothing marks them. All slices have the same type name for the debugger, so it may show the elements of one as those of
  another type. It may also mix up structs of two namespaces that have the same name and size.
- **If you click another frame while the first one still loads**, it may show the variables of the other frame until the next stop. Wait for the variables before
  you click. The cause is in Xcode's `lldb-dap` ([LLVM #124232](https://github.com/llvm/llvm-project/pull/124232)).
- `str`, enums and `Option` show raw or empty, and some local variables are missing.
- Expressions, watches and conditions are read as C++. Names, numbers and comparisons such as `i == 2` work, calls such as `name.len()` don't.
- A program that reads its input may wait forever, since there is no way to give it any. **Stop** ends it.
- When Blood traps, the top frame is the runtime's, and your code is below it. The function that trapped may show assembly instead of its line
  ([LLVM #165944](https://github.com/llvm/llvm-project/pull/165944)). The functions below it show theirs.
- After a crash that isn't a trap, Resume may stop at the same place again. **Stop** ends such a session.
- A breakpoint may stop twice in the same line, at two places of it. Resume goes on.
- The standard library has no sources to show while debugging, and takes no breakpoints: the files that Go to Declaration opens are put together by the plugin, and have
  other lines.
- There is no Debug for tests, on Windows and in Android Studio 2026.2. For a file such as `blood run main.blood`, and for `blood run` with other options
  than `--dev`, `--symbols` and `--offline`, such as `--release`, Debug is there, but only says why it can't start.

## Screenshots

The code is [a small example](docs/screenshots/demo).

**Code, project and structure:**

![Blood code with usage counts, next to the project and the structure view](docs/screenshots/overview.png)

**Completion** by type:

![A list of the fields and the function of the struct Line, behind a dot](docs/screenshots/completion.png)

**The compiler's errors**, here for a string where a number belongs:

![A string underlined in red, with the message: type_mismatch: expected u64, found str](docs/screenshots/errors.png)

**Implement Trait**, here in a new file, and Go to Implementation:

![A trait gets an implementation for the struct Line in a new file, and Go to Implementation leads there](docs/screenshots/implement-trait.gif)

**Extract Function**, and Call Hierarchy for the new one:

![A loop becomes the function subtotal, and a tree shows who calls it](docs/screenshots/extract-function.gif)

**Writing code**, with a fix that adds the arms of a `match`:

![Two arms of a match are filled in, and a package is added to package.blood with completion](docs/screenshots/typing.gif)

**Parameters** of a function while you type its arguments:

![A comment goes on in the next line, completion puts in a call, and a popup shows which parameter comes next](docs/screenshots/parameter-info.gif)

**Fixes for a signature** that lacks a service or an error:

![A function that reads a file gets its needs, its fails and a question mark from two fixes](docs/screenshots/effects.gif)

**From a service to what provides it:**

![A list with the layers of the service Prices and the places that provide it, and jumps to two of them](docs/screenshots/providers.gif)

**Introduce Variable:**

![A call and a condition become variables with names of their own](docs/screenshots/introduce-variable.gif)

**Quick documentation**, also of the standard library:

![A popup with the signature of std.Vec.is_empty](docs/screenshots/documentation.png)

**Find Usages:**

![A list of the usages of the function Line.total in two files](docs/screenshots/usages.png)

**Run icons** next to tests and `main`:

![Tests in Blood with icons that show how each of them ended, and a tree with the one that failed](docs/screenshots/run.png)

**Tests from Blood's cache** have a gray check mark, here after a change in one of three tests:

![One test changes and runs again with a green check mark, and the two others get a gray one](docs/screenshots/cached-tests.gif)

<sub>Screenshots of IntelliJ IDEA: Copyright © 2026 JetBrains s.r.o. IntelliJ IDEA and the IntelliJ IDEA logo
are trademarks of [JetBrains s.r.o.](https://www.jetbrains.com)</sub>

## Compatibility

The plugin depends only on the IntelliJ Platform, and needs version 2026.2 (build 262) or later. It was tested with Blood 0.0.20, 0.0.23 and 0.0.26.
Debugging needs the plugin Hexana. It was tested with Blood 0.0.26 and a nightly build of Hexana, 0.22.242, on macOS, in IntelliJ IDEA 2026.2.3.
Breakpoints, steps, variables, a trap and the normal end were also checked on screen in 2026.3.2. It was not tested on Linux.

| IDE | Status |
|---|---|
| IntelliJ IDEA 2026.2 and 2026.3 | Checked by the Plugin Verifier on each build |
| Android Studio Rabbit 3 (2026.2.3) | Checked by the Plugin Verifier on each build. No Debug, since it lacks the platform's debugger client |

## Building

```shell
./gradlew buildPlugin        # makes build/distributions/ij-blood-<version>.zip
./gradlew check              # runs the tests
./gradlew testRealDebugger   # debugs real programs, and isn't a part of check
./gradlew runIde             # starts an IDE with the plugin
./gradlew verifyPlugin       # checks the plugin against the IDEs above
```

`check` runs all tests with Hexana, and then those of the run icons and of setting up Debug three more times: `testWithoutHexana`, `testWithoutMcpServer` and
`testWithOldHexana`.

`testRealDebugger` needs `blood` and `lldb-dap`, and fails without them. On a Mac without developer mode, macOS may ask for a password.

The checksums of Android Studio are those for Linux and for macOS on ARM. Elsewhere, verify the plugin against one of the others, such as with
`./gradlew verifyPlugin -PverifyIde=IntellijIdea-2026.3.2`.

The lexer, the parser and the index can be tested on all of Blood's own sources, given a checkout of them:

```shell
./gradlew test -PbloodSources=../blood
```

The build uses JDK 21, which Gradle downloads if it finds none, but Gradle needs Java 17 or later to start.

What the build downloads has a fixed version and a checksum, except for the JDK: the dependencies and the IDEs in
[verification-metadata.xml](gradle/verification-metadata.xml), Gradle in
[gradle-wrapper.properties](gradle/wrapper/gradle-wrapper.properties), and the actions in the workflows by their commits.
After changing a version, add the new checksums, and review what changed. This needs an empty Gradle home, since Gradle
leaves out what it has read before:

```shell
GRADLE_USER_HOME=$(mktemp -d) ./gradlew --write-verification-metadata sha256 check buildPlugin verifyPlugin
```

This adds the JetBrains Runtime and Android Studio only for the current operating system. Take those for others from the
`.checksum` file next to the runtime's download, and from the
[list of Android Studio releases](https://jb.gg/android-studio-releases-list.json).

## Releasing

GitHub Actions has four workflows:

- **Build** runs on each push and pull request. It compiles the plugin, runs the tests, and verifies it against the IDEs above.
- **Blood sources** runs on each push and pull request too. It reads all of Blood's own `.blood` files with the plugin's lexer and
  parser, and resolves the names in a part of them, at the commit that [the workflow](.github/workflows/blood.yml) names. Run it by hand to
  try another commit or branch.
- **Release** is run by hand on `main`. It does the same as Build, and makes a GitHub pre-release with `ij-blood-<version>.zip`, `EULA.md`,
  `LICENSE.md` and `NOTICE.md`. The version is `1.<build counter>`: 1.141 for the first release, and then one more than the last release's.
  Its notes are `RELEASE_NOTES.md`, which has to start with that version. The build also puts its first
  section into the plugin as "What's new", for the IDE and Marketplace. A run that fails uses up no version. To rehearse a release, push to the branch `release-check`: that makes a draft, checks
  it, and deletes it. Releases are meant to be
  [immutable](https://docs.github.com/en/code-security/concepts/supply-chain-security/immutable-releases), with
  **Settings | General | Releases | Enable release immutability**.
- **Publish to JetBrains Marketplace** is run by hand with the version of a GitHub release. It uploads that release's ZIP as
  it is, and then marks the release as the latest.

Publishing needs a permanent token from [My Tokens](https://plugins.jetbrains.com/author/me/tokens) in the repository
secret `JETBRAINS_MARKETPLACE_TOKEN`. JetBrains Marketplace takes a plugin's first version only by hand, and has it as
[plugin 37676](https://plugins.jetbrains.com/plugin/37676-blood-language).

## Contributing

[docs/development.md](docs/development.md) says how the plugin works inside, and what to mind when changing it.
See [CONTRIBUTING.md](CONTRIBUTING.md), also for how to report a problem. A pull request accepts the Contributor License
Agreement in it.

## Thanks

- [Dima Loktev (@ptmt)](https://github.com/ptmt), from whose
  [rattle-intellij-plugin](https://github.com/ptmt/rattle-intellij-plugin) the code that runs commands from the gutter is adapted.
  [NOTICE.md](NOTICE.md) has its license.
- [Mike Hartington (@mhartington)](https://github.com/mhartington), from whose [idea-blood](https://github.com/mhartington/idea-blood),
  another plugin for Blood, **New | Blood File**, a part of the closing quotes and the indents are adapted. Its license is there too.

## License

[Apache License 2.0](LICENSE.md). The plugin comes "as is", as the [EULA](EULA.md) says in detail. [NOTICE](NOTICE.md) credits
[Blood](https://github.com/anomalyco/blood), some of whose examples are in [the tests](src/test/testData/blood).
