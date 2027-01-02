# Developing the plugin

What the code and the [README](../README.md) don't say by themselves, for whoever changes the plugin next, people and
coding agents alike. Correct this file in the same commit as what it describes.

## How it works

In `src/main/kotlin/com/jonnyzzz/blood`:

| Where | What |
|---|---|
| `BloodLexer`, `BloodParser` | Written by hand. A string is several tokens, since it may have code in it |
| `psi/Psi.kt` | `NamedElement` for all that has a name, `Kind` for what it is, `ReferenceElement` for each mention |
| `psi/Index.kt` | `DeclarationIndex`: where each name is declared, by its name, full path, container, implemented type, and for the prelude |
| `psi/BloodReference.kt` | What a name means: variables, then paths, then members |
| `psi/Implementations.kt` | Which functions implement one of a trait or a service |
| `psi/Types.kt`, `psi/Members.kt` | Simple types of expressions, and all that a type or a namespace has |
| `features/ImplementTrait.kt` | Implement Trait and the missing functions of an `impl`. `Signatures` writes those as another file needs them |
| `features/ExtractFunction.kt` | Extract Function. `Extraction.of` says what the new function takes and returns, or why it can't be made |
| `features/ChangeSignature.kt` | Change Signature: the dialog, and what changes in declarations, calls and implementations |
| `psi/Providers.kt`, `features/GoToProviders.kt` | From a service to its layers, bundles and each `provide`, with an index of these |
| `features/CallHierarchy.kt` | Callers and callees. Names that are only a guess don't count as callees |
| `features/NewProject.kt` | New Project, for IntelliJ IDEA, for small IDEs and, as an action, for Android Studio. All of them run `blood new` |
| `features/`, `Editing.kt` | The IDE's features, registered in `plugin.xml` |
| `run/Commands.kt`, `run/Run.kt` | The commands behind the icons in the gutter, and running them in a plain console |
| `run/TestRuns.kt` | What `blood test --json` says, and the way to the tree of tests, if the IDE has one |
| `run/TestTree.kt` | Runs `blood test --list --json` for the names, then one `blood test --json`, and fills the IDE's tree of tests |
| `run/Debugging.kt` | What any debugger needs from Blood: what can be debugged and where a breakpoint may be, the build, the names of the traps, and the messages |
| `run/DebugSetup.kt` | What the IDE lacks for Debug, and the action Set Up Blood Debugging that says so. Knows Hexana only by names |
| `hexana/HexanaDebug.kt` | Debug with the plugin Hexana. An optional part, registered in `com.jonnyzzz.blood.hexana.xml` |
| `tool/Check.kt` | Runs `blood check` and shows its errors |
| `tool/Lint.kt` | The warnings of `blood lint`, which runs after a check without errors, and their fixes |
| `tool/EffectFixes.kt` | Fixes for a missing `needs` or `fails`, from the text of the compiler's errors |
| `tool/CodeFixes.kt` | Fixes for other errors, from the text of the compiler too |
| `tool/Refusals.kt` | Why `blood` checked nothing, and the banner that says so |
| `features/TypeHints.kt`, `features/Templates.kt` | Types of variables in gray, and the templates |
| `features/PackageCompletion.kt`, `run/Launcher.kt` | Completion in `package.blood`, and the commands behind its icon |
| `tool/UnknownNames.kt` | Which name an error is about, and the fix with the name that the compiler suggests |
| `features/Spot.kt` | What may stand at the caret, from the tokens in front, so that completion leaves out the rest |
| `psi/Effects.kt` | The services and errors of a signature and of a body, and an index of how often signatures have each |
| `tool/Mirror.kt` | The copy of a package or a workspace with the text of the editors, for the checks while someone types |
| `tool/Library.kt` | The standard library. An installed Blood has no sources of it, so this puts them together from `blood map` and `blood show`, once for each version, in the IDE's caches. `LibrarySources.isIn` tells whether a file is one of these |

## What must stay true

- **The parser leaves types and expressions as flat runs** of names and brackets. So `Types` reads backwards from a `.`.
- **`Types` finds a type or says nothing**, and doesn't guess. It gives no type to `let a = 5`, which later code may make a `u8`. It looks at no more than
  `MAX_TRIED` operands or branches, since each may depend on others. An argument such as `.None` can't tell a type parameter, because its own type
  comes from there. To check new rules, write the inferred types into Blood's packages, and let `blood check` read them.
- **Resolving a name must not parse unrelated files.** Ask `DeclarationIndex` first, choose among its `Place`s, and only then get the element.
- **Raise `DeclarationIndex.getVersion()` when what it stores changes**, which includes the parser and the order of `Kind`.
- **No long search in one read action.** The window freezes as soon as something wants to write. `Implementations` asks the index for the name,
  since a search for all mentions of a service froze a big project for 7 seconds.
- **`ProviderIndex` has the service in front of the name of a layer** in its keys, since hundreds of layers are called `Live`. `Providers` stops at
  `MAX_SITES`, and reads no more than `MAX_READ`: Blood's own code has 26,000 `provide`s. There, the slowest of 540 services takes 0.16 seconds.
- **Completion leaves out what Blood doesn't take there**, but never what it does. After a change to `Spot` or to the lists of words, take words
  out of Blood's own code and see whether completion still offers them. That found five places that were too strict.
- **Lookahead and recursion have limits** (`MAX_AHEAD`, `MAX_DEPTH`). Without them, broken code hangs the editor.
- **References are soft**, and a name that is too ambiguous leads nowhere (`MAX_CHOICES`) rather than to a guess.
- **The compiler's errors don't use `ExternalAnnotator`.** The IDE asks one only after a change of the text, and not reliably after a save, even
  if one restarts the highlighting. `CheckTest` has the case.
- **The compiler counts columns in characters**, and the IDE in UTF-16. `Diagnostic.range` converts them.
- **`blood` runs only in trusted projects**, also for the run icons. What the plugin runs by itself has `BLOOD_TOOLCHAIN_AUTO=0`: a package
  can name a compiler version, which `blood` would download otherwise, as it does for what the user runs. A project has one check at a time.
- **Only `com.intellij.modules.platform` is a required dependency**, so that the plugin loads in every IDE. The tree of tests is in a plugin of
  its own, `intellij.testRunner.plugin`, so only `TestTree.kt` may use its classes. Without it, tests run in a plain console. Use no internal API. The Plugin
  Verifier reports one experimental one, `AdditionalLibraryRootsListener`, which has no replacement.
- **Only the package `com.jonnyzzz.blood.hexana` may use Hexana's classes**, and nothing outside of it may name its own. It is a content module with a class
  loader of its own, and is left out without Hexana. With Hexana 0.22, which lacks the extension point, it does nothing. `PartsTest` checks that.
- **`Debugging` and `Commands` know no debugger**, also not in a comment.
- **Each message of Debug goes through `Debugging.failure`**, since the IDE shows it as HTML.
- **No breakpoints in the plugin's own files of the standard library.** Their lines aren't those that the debugger knows, so one would never stop, or
  stop in another function.
- **Nothing is installed without a click, or from an untrusted project.** `DebugSetup.of` is asked each time the menu opens, and again at the click. It keeps nothing and
  listens to nothing: what waits for a restart is in the platform's `InstalledPluginsState`.
- **The plugin's name and ID are both in `build.gradle.kts` and in `plugin.xml`.** The ID can't change after the first upload to Marketplace.
  The name must not have "IntelliJ", "IDEA", "JetBrains" or "Plugin" in it (`PluginNameTest`).
- **`blood lsp` can't be on for everyone.** It reports errors of unsaved text, and leaves no `.blood` folder. But for Blood's own `pkg/http`, Blood 0.0.20
  took 10 GB of memory and gave no answer within 18 seconds of an edit, and 0.0.23 took as much and gave none in 40 seconds.
- **The line that is being written shows no errors** until 1.5 seconds after the last change (`Checks.isBeingWritten`), neither the parser's nor the
  compiler's. A `syntax_error` of the compiler counts only for the exact text that it has read.
- **Checks while typing run in a copy**, never on the user's files, and only for code that the parser finds complete: for broken syntax, the
  compiler reports nothing else, and all other errors would vanish. Two checks in a row over 3 seconds turn them off until the project is
  opened again. In all of Blood, one takes 4 to 7 seconds and 5 GB of memory. In a package of 30 files, it takes 0.3 seconds.
- **Tests run as in a terminal**, all in one `blood test`. Running them in portions would show results earlier, but changes `--fail-fast` and
  the order, and costs half a second each. When Blood can report as it goes (anomalyco/blood#5811), `TestProcess` should read that.
- **Code from others is named in `NOTICE.md`**, with its license, and at the top of the file that has it.

## What Blood does

Found by trying Blood 0.0.20 and 0.0.23, and in its sources. Look again when a new version comes.

- **`blood test --json` prints one object, after the last test.** No other format says anything earlier either, and there is none for TeamCity
  or JUnit. We asked for live results in [anomalyco/blood#5811](https://github.com/anomalyco/blood/issues/5811). An answer there warns that
  the runner may finish one test twice, in the VM and then natively, so a stream has to be read with that in mind.
- **In that object**, `choices` has the tests. `observation` is `null` for one that didn't run, and its `stop` is `Complete` for one that
  passed. A `refusal` means that the compiler didn't accept the test. An error in the code gives no `choices`, but `refusals`.
- **A test is called by its namespace, a `.` and its name**, and the name may have dots, spaces and quotes. No function of that namespace can have
  the same name, so `blood test "<whole name>" ...` runs exactly these tests. With no names at all, it runs every test.
- **The times of `--slowest` mislead**, since tests that run in one batch share its time. So the tree shows none.
- **Runs in one package wait for each other**, and each costs about half a second: 600 small tests took 1.5 s together, and listing them 0.4 s.
- **Results are cached**, only those of tests that passed. Such a test has `"cached": true` in its `choices`, and `CachedTests` keeps that for the gutter. Set `BLOOD_NO_VERDICT_CACHE=1` to measure or to see slow tests again.
- **`blood check` and `blood test` read saved files only.** The IDE saves all before it runs something.
- **In a workspace, errors have paths from the folder of `workspace.blood`**, also if `blood check` runs in a package. But for a package that isn't a
  member, they start at the package. `Checks` accepts both.
- **An error of a whole function has its place in another form** in 0.0.23: `(a.f) at expression 0 (in a.blood:3:1)`, where 3:1 is the start of the
  comment above the function. 0.0.26 names the braces of the body instead. The plugin underlines the function's name.
- **A failed `assert a == b` prints `1 != 2`** in `detail`, behind the line with the place, for numbers and strings. For lists, structs and `bool` it prints no
  values. `std.test.expect(got, want)` has them for more types.
- **An `impl` can't repeat `from { .. }` or the default values of its trait**, and has to repeat `needs` and `fails`. `Self` is fine in it. Blood has nothing
  like `todo()`, so Implement Trait leaves the code empty, and the compiler says what is missing.
- **Since 0.0.23, Blood keeps its data in `~/.cache/blood/v1/ws/<key>`**, and before in `.blood` in the project. The key depends on the folder, so
  the copy for checks while typing has the same path each time, and doesn't fill the disk with new ones.
- **The path in an error of `blood check` is behind the last ` at `**, since messages have that word too, as in "provide it at the root".
- **The compiler doesn't look for a plain name in the namespaces around**: `Error` of `jwt` has to be `jwt.Error` in `jwt.bench`.
- **`blood check` follows no symbolic links** to files, so a copy needs real ones. A `--db` folder belongs to one workspace, and can't be
  shared with a package outside of it.
- **Before 0.0.22, `blood run` refused a `main` that isn't the package's `entry`**, with "unsupported generics"
  ([#28](https://github.com/jonnyzzz/ij-blood/issues/28)). That was Blood's bug, not the plugin's.
- `let a = b` needs no type, except for `.None` and `.Some(1)`, lists, `3 == 3`, characters, and calls such as `Json.read(..)` that return `Self`.
  A plain number is fine if a later use gives it a type, which the bounds of a range and the items of a tuple don't.
- A variable for a field, `let r = d.raw`, is a view. What borrows from it can't be returned.
- `quote`, `try`, `from`, `needs`, `fails` and `provide` are names in the head of an `if` or a `while`: `if at < from { .. }`.
- The checker infers types in both directions with unification, and settles a method call only when its receiver's type is known. The language server
  only reads what a finished check found: its hover shows the signature of what is called, and never the type of a variable.
- **Operators can't be overloaded**, so only numbers and `simd` have arithmetic, and both sides have one type, those of `<<` too. A comparison is a
  `bool`, but for `simd` a vector of them. A number that nothing gives a type is a `u64`, or an `f64` if it has a `.` or an exponent.
- **`try f()` is a `Result`** only if all errors in it are of one type. In `f()?`, the `?` takes the errors of `f` if it has any, and an `Option` stays one.
- `html"<p>"` calls the `@interpolator` function `html.begin`, and then `finish` of what that returns.
- **`blood lint --json` prints the errors of `blood check`** and no findings if there are errors, so the plugin runs it only after a check without
  any. It ends with 1 if it found something. The place of an unused variable covers the rest of its block, and 0.0.23 gives none for a whole definition.
- **The clauses of a function have one order:** `from`, `needs`, `fails`, `requires`, `ensures`. The last two take a condition without braces.
- **An `impl` is always `impl Trait for Type`**, and no trait or service can be the type of a parameter. An error is a struct or an enum.
- **Errors come one step at a time.** While a name is unknown, there are no errors about types, and of a function's missing services and errors
  it tells only the first. So `AddEffect.others` looks for the other calls itself, and only in a function that the
  compiler has told of. Blood's own code compiles, so `Effects.missing` must find nothing there: it does for 1 of 29,600 functions.
- **A mistake in `package.blood` stops everything.** `blood check --json` then has no `diagnostics`, but `"error": "workspace_refused"` and a `message`. A
  version in `toolchain:` that isn't installed gives no JSON at all, only a line on stderr and the exit code 2.
- **`blood pkg search --json`** lists Blood's own packages with the access they need, without the network and in a few milliseconds.
- **`blood new` replaces no files** and refuses instead. A package's name has only ASCII letters, digits, `_` and `.`.
- **A parameter without `move` or `mut` is only borrowed**, a `str` too: it can't be moved out, and no part of it returned that doesn't copy. One with
  `mut` has to have a value at the end, needs `mut x` in the call, and works for numbers too. `move` in the call is optional.
- **Only a closure or an `@caller` parameter may follow one with a default value.** Arguments have no names, and a closure can stand behind the
  call: `f(a) { x => .. }`.
- `@overflow(wrap)` decides what `+` does in a function, so code that moves to another one has to take it along.
- `.clone()` and `.copy()` are built into the compiler and have no declaration, so nothing to go to.
- **A trap calls a function `__blood_trap_<kind>`** and ends the program with the code 101. The debugger stops only at those in `Debugging.TRAPS`, which
  are from Blood 0.0.26. Without its name there, a trap ends the program without a stop. But not each such name is a trap: programs call
  `__blood_trap_guard_reset` all the time, and healthy ones would stop. If `RealDebuggerTest.testTrapNames` fails with a new Blood, look at the text
  around the name in `blood`. If it is declared `noreturn` and called at the trap itself, it belongs in `TRAPS`, and else in `NOT_TRAPS` of the test.
- **`blood build --dev --symbols`** writes the lines for the debugger, but not for Windows. On macOS they are in a second file next to the program,
  `program.dSYM`, so each build for the debugger has a folder of its own. It is deleted after a failed or cancelled build, and otherwise when the IDE closes, since
  Hexana doesn't tell when a session ends.

## What the IDE does

- The list of Related Symbol in 2026.3 reports an error, "PSI element … is provided on EDT", when a chosen `GotoRelatedItem` has an element. Ours has none,
  and opens the file on its own.
- **The tree hides a namespace until it has started**, so `TestProcess` starts all of them at once. It also hides tests that passed, unless
  the user turns that off: a run without failures shows only the root.
- **Don't send `testCount`** when the tree is sent first. The IDE counts the tests twice then.
- **The gutter finds a test's result by its URL**, from `TestUrls`. It has to be the same in the tree and in `SourceRunMarkers`.
- **The test runner can't be turned off** in `disabled_plugins.txt`. To see the plugin without it, change its ID in `plugin.xml` in a copy of the ZIP.
- **Hexana takes effect only after a restart**, whether it was installed, updated, enabled or disabled. Until then, an old version stays loaded.
- **The calls that enable a plugin are internal**, and `installAndEnable` says nothing about the restart if a plugin was only disabled. So for enabling and updating, the
  hint opens **Settings | Plugins**.
- **On macOS, `Messages.showDialog` puts the focus on the first button that isn't the default one**, unless it is told which. Space then presses that one, and Enter still
  the default one. Elsewhere, the default button has the focus.
- **lldb-dap may give assembly instead of the line for the function that trapped**, since it looks at the address behind the call. It is a bug, fixed in LLVM
  ([#165944](https://github.com/llvm/llvm-project/pull/165944)). Xcode's lldb-dap still has it.
- **Xcode's lldb-dap mixes up the variables of two frames** that load at the same time. It is a bug, fixed in LLVM
  ([#124232](https://github.com/llvm/llvm-project/pull/124232)). If a test gets the variables of another frame, look here first.
- **After Stop, the program may still be in the system's list** though it has ended, with the state `Z` in `ps`. `ProcessHandle.isAlive` is true for it.

## Tests

| For | Test |
|---|---|
| Following a name | `ResolveTest`: a small project, where `<use>` has to lead to `<def>` and nothing else |
| Unfinished or damaged code, and hangs | `BrokenInputTest` |
| Time that grows faster than the file | `PerformanceTest`, which compares two sizes and not seconds |
| Typing, colors, structure, documentation, folding | `EditorTest` |
| Completion | `CompletionTest` |
| Rename and Safe Delete | `RefactoringTest` |
| Introduce Variable | `IntroduceVariableTest` |
| Implement Trait, and missing functions | `ImplementTraitTest` |
| Extract Function and Change Signature | `ExtractFunctionTest`, `ChangeSignatureTest` |
| Call Hierarchy | `CallHierarchyTest` |
| What provides a service | `ProvidersTest` |
| The warnings of `blood lint`, and New Project, with a script in place of `blood` | `LintTest`, `NewProjectTest` |
| The parameters shown in a call | `ParameterInfoTest`, `ClosureParameterTypesTest` |
| The compiler's errors, with a script in place of `blood` | `CheckTest` |
| Fixes for a missing `needs` or `fails`, with the messages of Blood 0.0.23 | `EffectFixesTest` |
| Other fixes, with the messages of Blood 0.0.26 | `CodeFixesTest` |
| Types in gray, templates and unfinished words | `TypingHelpTest` |
| `package.blood`, and why Blood refuses a package | `PackageFileTest` |
| What an audit of the whole code has found: order of calls, scopes, signatures, huge lists | `AuditTest` |
| Unknown names, with the messages of Blood 0.0.26 | `UnknownNamesTest` |
| Run icons, links, and reading what `blood` prints | `ToolTest` |
| The tree of tests, with a script in place of `blood` | `TestTreeTest` |
| Debug up to the start of the session, with Hexana and a script in place of `blood` | `DebugTest` |
| What the IDE lacks for Debug: the entry, its dialog and the setting, with each set of plugins | `DebugSetupTest` |
| That Hexana is an optional part | `PartsTest` |
| Whole sessions with Hexana and the real `blood` and lldb-dap. Only `./gradlew testRealDebugger` runs it | `RealDebuggerTest` |

Don't run the same Gradle test task twice at a time. Both runs share the sandbox and its indexes, and fail with "Cannot create child file" or an `EOFException`.

`check` has four test tasks, each with a sandbox of its own. `test` runs everything but `RealDebuggerTest`, with Hexana. The others run only `DebugSetupTest` and
`ToolTest`: `testWithoutHexana` and `testWithoutMcpServer` with that plugin disabled, and `testWithOldHexana` with Hexana 0.22. They have one class loader for all plugins, so they
can't notice a class that is missing in a real IDE. `PartsTest` looks for that in the compiled classes.

Run `./gradlew testRealDebugger` after a change to Debug, and with a new Blood or Hexana. `check` and GitHub don't. It fails without `blood` or lldb-dap. On a Mac without
developer mode, which `DevToolsSecurity -status` tells, macOS may ask for a password.

`RealDebuggerTest` prints lines that begin with `Limit:`, for what is up to lldb-dap and Hexana. The README has the limits that occur, so correct it if these lines
change. Its output is in `build/test-results/testRealDebugger`.

After a change to the lexer, the parser, the index or resolving, also run what the **Blood sources** workflow runs:

```shell
./gradlew test --tests '*Sources*' -PbloodSources=../blood
```

At Blood's commit `bcce56d`, all 5,931 files parse without problems. In every eighth file of `pkg`, 100% of the names, 99.9% of the variants, 99.1% of
the labels and 97.6% of the members lead to a declaration. The test fails somewhat below that. Raise these limits when resolving gets better, and
don't lower them to make a change pass.

The same test passes with the 6,135 files of Blood 0.0.23 and the 6,553 of 0.0.26.

Only `RealDebuggerTest` runs the real `blood`, and so does the screenshot tool. After a change to resolving or to Rename, it is worth it to rename some hundred random
declarations in packages of a copy of Blood, and to run `blood check` on each result. That found most of Rename's bugs, which no other test had.
For Introduce Variable, one random expression in each function of a dozen packages was put into a `let`: the compiler refused 0.2% of 10,000.
For Extract Function, 2,764 pieces of code in three packages were extracted one after the other: the compiler refused 2 of the results.
Changed signatures were checked in the same way, and all compiled.
For the fixes of signatures, `needs` and `fails` were cut from 91 functions in four packages. Three rounds of the compiler's errors and their
fixes brought all packages back to no errors.
Rename those with a warning too, to see whether it is right. Dialogs and freezes show only in a real IDE with a big project.

### In a real IDE

Before a release, try what changed in an installed IDE with the real `blood`. Each of these runs found something that all tests had missed. The
screenshot tool does that with a script of its own, such as [tests.txt](screenshots/tool/tests.txt), and prints what it found:

```shell
./gradlew buildPlugin
DEMO=<a project> python3 docs/screenshots/tool/make.py "/Applications/IntelliJ IDEA.app" build/distributions/ij-blood-1.0-dev.zip <script> <folder for pictures>
```

- **What a script can check:** `error`, `has` (text in a file), `follow` (where a link in the output leads), `console`, `tests` (the rows of the
  tree), `problems` (each error with its range), `until` (how long until an error shows), `offers` (what completion lists) and `dialog`. The commands are in `Shot.java`.
- **`offers` needs the window to have the focus**, and says so if it hasn't. The IDE closes the list at once then, with any version of the plugin.
- **Look at the pictures too.** A run without errors in the log once had an empty tree.
- **Start with `smart`**, which waits for the index, and `wait` some seconds. On a busy computer, the icons in the gutter come later.
- **Try an action more than once** if it opens a file or a project. New Project once left the IDE locked with all processors busy, but not
  each time: an editor opened inside the callback of a VFS refresh, which runs under the lock for writing. Open it with `invokeLater`.
- **To use another Blood**, put its folder first in `PATH`. The plugin looks there before `~/.blood/bin`.
- Each run leaves a folder `blood-shot-*` with the log in the temporary folder. Delete it afterwards.

### Debugging by hand

Do this in 2026.2 and in 2026.3. The project's `package.blood` has the entry `debug_demo.main`, and this is `main.blood`, where the lines matter:

```
namespace debug_demo

pub fn half(n: u64) -> u64 {
    n / 2
}

/// Traps when `count` is 0.
pub fn average(sum: u64, count: u64) -> u64 {
    sum / count
}

pub fn main() needs { std.sys.Stdio } fails { std.sys.IoError } {
    let sum = 0u64
    for i in 1..4u64 {
        sum += half(i * 2)
    }
    std.sys.Stdio.write_out("sum=$sum\n")?
    let none = sum - 6
    std.sys.Stdio.write_out("${average(sum, none)}\n")?
}
```

1. With Hexana, set a breakpoint in line 15, and choose Debug at the icon of `main`. It stops there with `i` = 1 and `sum` = 0, and after Resume with `i` = 2 and
   `sum` = 1. Step Into leads to `debug_demo.half`, and Step Out back. Without the breakpoint, Resume leads to the trap, with `debug_demo.average` and
   `debug_demo.main` in line 19 among the frames. Resume ends the program with the code 101. There is no **Set Up Blood Debugging…** in the menu or in Find Action.
2. Cancel during the build: no message and no session. With `--release` in the run configuration: one message that says why not.
3. Without Hexana, with Hexana disabled, with MCP Server disabled and with Hexana 0.22: the entry is last in the menu, and its dialog says what is missing. After an
   install, an update or an enabling without a restart, it says that a restart is missing. Nothing opens by itself when the IDE starts.
4. In an untrusted project without Hexana: no entry. After trusting it, the entry is there.
5. Android Studio 2026.2: the plugin loads, code runs, and there is no entry, no checkbox for it in the settings, and no error in the log.

## Pictures and video

What they may and may not show is in [AGENTS.md](../AGENTS.md#demos). The tool prints each red place in a recording with its time, and rejects the recording,
unless its script has the line `# Shows errors`. It also rejects one with an error in the IDE's log.

The IDE closes hints and lists when its window loses the focus, so a script with those takes it with `focus`, and `active` checks that. Record only while
nobody uses the computer: what someone types goes into the recording.

If the computer is in use, record in a macOS VM of [Tart](https://tart.run), with a display such as `1600x1000pt`, which is one with 2x. Three things
to know:

- A folder shared with `--dir` gave empty files when the IDE was copied from it. Copy with `tar` over SSH, and compare checksums.
- The IDE asks for its user agreement in a new system, and waits. Only who uses the IDE can accept that.
- `tart exec` starts programs in the session with the screen.

`docs/screenshots/tool/make.py` makes all of them in one go, in an installed IntelliJ IDEA on macOS with settings of its own, from what
`docs/screenshots/tool/script.txt` says and with the code in `docs/screenshots/demo`:

```shell
./gradlew buildPlugin
python3 docs/screenshots/tool/make.py "/Applications/IntelliJ IDEA.app" build/distributions/ij-blood-1.0-dev.zip
```

`run.png` comes from `tests.txt` instead, with one more run of the tool:

```shell
python3 docs/screenshots/tool/make.py "/Applications/IntelliJ IDEA.app" build/distributions/ij-blood-1.0-dev.zip docs/screenshots/tool/tests.txt docs/screenshots
```

The short recordings of single features come from a script each, and have its name: `introduce-variable.txt` makes `introduce-variable.gif`. A new
feature that one can see gets one too. It goes into the README, and with its full address into `RELEASE_NOTES.md`, from where it gets into
"What's new" of the plugin. Merge the picture before the release, since the address is that of `main`:

```shell
python3 docs/screenshots/tool/make.py "/Applications/IntelliJ IDEA.app" build/distributions/ij-blood-1.0-dev.zip docs/screenshots/tool/effects.txt docs/screenshots
```

`providers.txt` needs the project with a service: put `DEMO=docs/screenshots/demo-services` before the command.

The video for YouTube, in 4K with captions, and its thumbnail come from `youtube.txt`. They are too big for the repository, so give it
another folder:

```shell
python3 docs/screenshots/tool/make.py "/Applications/IntelliJ IDEA.app" build/distributions/ij-blood-1.0-dev.zip docs/screenshots/tool/youtube.txt ~/Movies/ij-blood
```

The window comes to the front once, for the list of completion. It leaves out JetBrains Air, which has nothing to do with this plugin.
**Give the IDE a folder for its settings before it starts**, as the script does. Else it offers to import those of the installed IDE, and opens its projects.

## Changing versions

- **An IDE to verify against** is in three places that must agree: `verifiedIdes` in `build.gradle.kts`, the matrix in
  `build.yml`, and the README's table.
- **Blood's commit** is `BLOOD_COMMIT` in `blood.yml`. The examples in `src/test/testData/blood` are from the same one.
- **Checksums:** the README says how to add them. Android Studio is listed for Linux, as in CI, and for macOS on ARM.
- **The IDE to build with** is in two places in `build.gradle.kts` that must agree: `intellijIdea(..)`, and its build number `platformBuild` for the
  test framework and the Java compiler. Without that number, Gradle once chose another build of them on its own, and the checksums refused it.
- **A new dependency on a part of the IDE**, such as `bundledPlugin`, adds checksums for hundreds of its modules. Check that no old one changed.
- **The build writes `ivy-*.xml` files itself**, in the order of the files on the disk. The one of the test runner differed between macOS and the
  Linux of CI, so it is trusted without a checksum. The jars that it lists do have checksums.
  The one of MCP Server, which Hexana needs, is trusted for the same reason.
- **Hexana** is a nightly build in `build.gradle.kts`, until a release has the extension point `nativeDebugProvider`. Until then `verifyPlugin` fails in each IDE with
  exactly one compatibility problem, `Package 'org.jetbrains.hexana.debugger' is not found`, because it takes the released Hexana 0.22. Any other problem is a bug. To
  see the rest in green, put `externalPrefixes = listOf("org.jetbrains.hexana")` into `pluginVerification`, and don't commit it. **When Hexana is released:**
  put its version in place of the nightly, renew the checksums, and see that `verifyPlugin` and `testRealDebugger` pass. Don't release the plugin before: its hint would
  install a Hexana that can't debug.
- **Say with which Blood you tested** in the README's part on compatibility.
- Use no snapshot versions, and pin actions by commit.

## Releasing

The order that works:

1. Merge the pull request once all its checks have passed, with `RELEASE_NOTES.md` for the next version in it.
2. Run **Release** on `main`, and compare the files of the release with the repository's: the version and the ID in `plugin.xml`, and the documents.
3. Run **Publish to JetBrains Marketplace** with that version. It answers `"approve":false`, since JetBrains reviews each version, so far
   within a day. [This list](https://plugins.jetbrains.com/api/plugins/37676/updates) has `"approve": true` afterwards.

What to mind:

- **After a change to a workflow or the build, rehearse:** `git push origin main:release-check`, and delete the branch after the run.
- **Don't push workflow changes to `main` while a release or a rehearsal runs.** GitHub then refuses to create the release.
- **`RELEASE_NOTES.md` has to start with the next version**, or the release stops at once. Its first section is
  also what the IDE and Marketplace show as "What's new": the build puts it into `plugin.xml`, and a release without it stops.
- **Don't rehearse while a release waits to start.** GitHub keeps only one waiting run, and would drop the release.
- **The files and the tag of a published release are final**, as releases are immutable. A fix needs the next version. Only the notes can
  still be changed.

## Writing about the plugin

- Say "IntelliJ-based IDEs", not "JetBrains IDEs", and name Android Studio.
- Say that the plugin is unofficial, and don't use Blood's logo as ours.
- Name only what a published version has.

Where the plugin is mentioned, or should be:

| Where | State on 2026-12-27 |
|---|---|
| [JetBrains Marketplace](https://plugins.jetbrains.com/plugin/37676-blood-language) | Published |
| [Blood's first issue](https://github.com/anomalyco/blood/issues/1), which asks for an IDEA plugin | Has a comment with a link |
| [The author's blog](https://jonnyzzz.com/blog/2026/12/24/blood-plugin-for-intellij/) | Published |
| [Awesome Blood](https://github.com/hashgraph-online/awesome-blood/pull/10), [#18](https://github.com/jonnyzzz/ij-blood/issues/18) | Listed. A change there may touch only the README's line |
| [Blood's website](https://github.com/anomalyco/blood/issues/3789), [#19](https://github.com/jonnyzzz/ij-blood/issues/19) | Asked, no answer |
