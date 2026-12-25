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
| `features/`, `Editing.kt` | The IDE's features, registered in `plugin.xml` |
| `run/` | The commands behind the icons in the gutter |
| `run/TestTree.kt` | Runs `blood test --list --json` for the names, then one `blood test --json`, and fills the IDE's tree of tests |
| `tool/Check.kt` | Runs `blood check` and shows its errors |
| `tool/Library.kt` | The standard library. An installed Blood has no sources of it, so this puts them together from `blood map` and `blood show`, once for each version, in the IDE's caches |

## What must stay true

- **The parser leaves types and expressions as flat runs** of names and brackets. So `Types` reads backwards from a `.`.
- **Resolving a name must not parse unrelated files.** Ask `DeclarationIndex` first, choose among its `Place`s, and only then get the element.
- **Raise `DeclarationIndex.getVersion()` when what it stores changes**, which includes the parser and the order of `Kind`.
- **No long search in one read action.** The window freezes as soon as something wants to write. `Implementations` asks the index for the name,
  since a search for all mentions of a service froze a big project for 7 seconds.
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
- **The plugin's name and ID are both in `build.gradle.kts` and in `plugin.xml`.** The ID can't change after the first upload to Marketplace.
  The name must not have "IntelliJ", "IDEA", "JetBrains" or "Plugin" in it (`PluginNameTest`).
- **`blood lsp` can't be on for everyone.** It reports errors of unsaved text, and leaves no `.blood` folder. But for Blood's own `pkg/http`, Blood 0.0.20
  took 10 GB of memory and gave no answer within 18 seconds of an edit.
- **Tests run as in a terminal**, all in one `blood test`. Running them in portions would show results earlier, but changes `--fail-fast` and
  the order, and costs half a second each. When Blood can report as it goes (anomalyco/blood#5811), `TestProcess` should read that.
- **Code from others is named in `NOTICE.md`**, with its license, and at the top of the file that has it.

## Tests

| For | Test |
|---|---|
| Following a name | `ResolveTest`: a small project, where `<use>` has to lead to `<def>` and nothing else |
| Unfinished or damaged code, and hangs | `BrokenInputTest` |
| Time that grows faster than the file | `PerformanceTest`, which compares two sizes and not seconds |
| Typing, colors, structure, documentation, folding | `EditorTest` |
| Completion | `CompletionTest` |
| Rename and Safe Delete | `RefactoringTest` |
| The compiler's errors, with a script in place of `blood` | `CheckTest` |
| Run icons, links, and reading what `blood` prints | `ToolTest` |
| The tree of tests, with a script in place of `blood` | `TestTreeTest` |

After a change to the lexer, the parser, the index or resolving, also run what the **Blood sources** workflow runs:

```shell
./gradlew test --tests '*Sources*' -PbloodSources=../blood
```

At Blood's commit `bcce56d`, all 5,931 files parse without problems. In every eighth file of `pkg`, 100% of the names, 99.9% of the variants, 99.1% of
the labels and 97.6% of the members lead to a declaration. The test fails somewhat below that. Raise these limits when resolving gets better, and
don't lower them to make a change pass.

No test runs the real `blood`: the screenshot tool does. After a change to resolving or to Rename, it is worth it to rename some hundred random
declarations in packages of a copy of Blood, and to run `blood check` on each result. That found most of Rename's bugs, which no other test had.
Rename those with a warning too, to see whether it is right. Dialogs and freezes show only in a real IDE with a big project.

## Pictures and video

`docs/screenshots/tool/make.py` makes all of them in one go, in an installed IntelliJ IDEA on macOS with settings of its own, from what
`docs/screenshots/tool/script.txt` says and with the code in `docs/screenshots/demo`:

```shell
./gradlew buildPlugin
python3 docs/screenshots/tool/make.py "/Applications/IntelliJ IDEA.app" build/distributions/ij-blood-1.0-dev.zip
```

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
- Use no snapshot versions, and pin actions by commit.

## Releasing

- **After a change to a workflow or the build, rehearse:** `git push origin main:release-check`, and delete the branch after the run.
- **Don't push workflow changes to `main` while a release or a rehearsal runs.** GitHub then refuses to create the release.
- **`RELEASE_NOTES.md` has to start with the next version**, or the release stops at once. Update `change-notes` in `plugin.xml` with it.
- **Don't rehearse while a release waits to start.** GitHub keeps only one waiting run, and would drop the release.
- **The files and the tag of a published release are final**, as releases are immutable. A fix needs the next version. Only the notes can
  still be changed.
