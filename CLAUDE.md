# Blood Language, a plugin for IntelliJ-based IDEs

Read only what the task needs:

- [Code map](docs/development.md#how-it-works)
- [Rules that must stay true](docs/development.md#what-must-stay-true): before any change to the code
- [Tests: where to add one, and what to run](docs/development.md#tests)
- [What Blood does](docs/development.md#what-blood-does) and [what the IDE does](docs/development.md#what-the-ide-does), found the hard way
- [Checking in a real IDE](docs/development.md#in-a-real-ide): before a release
- [Pictures and video](docs/development.md#pictures-and-video)
- [Changing versions and checksums](docs/development.md#changing-versions)
- [Releasing, step by step](docs/development.md#releasing), and [the workflows](README.md#releasing)
- [Writing about the plugin](docs/development.md#writing-about-the-plugin): the wording, and where it is mentioned
- [Features and limits](README.md#features)
- [Build commands](README.md#building)

## Demos

These hold for each GIF, video and picture, wherever it is shown:

- **No red code while it is being written.** If the code is right in the end, nothing on the way may be underlined. Red is only for a demo of errors and their
  fixes. When something is red, look for a bug in the plugin first, and don't hide it with shorter pauses or another example.
- **No errors of the IDE**, such as "IDE errors occurred" in the corner. Also one that the recording tool has caused spoils it.
- **The code is valid Blood**, compiles, and stays formatted. After Implement Trait, for example, the caret is on a new line between the braces.
- **The IDE helps to write it.** Use the plugin's own completion, templates, fixes and refactorings, and don't type what they can do.
- **It looks as in daily work:** the highlighting runs as often as in a real IDE.
- **Each new feature that one can see gets a short GIF**, in the README and in "What's new".
- **No JetBrains Air** in the picture.
- **Look at each recording** before it is published, also in the middle. `make.py` throws away one with red code or an error in the log, but sees nothing else.
