# 1.144

Typing gets smoother, with thanks to [Mike Hartington](https://github.com/mhartington), from whose plugin [idea-blood](https://github.com/mhartington/idea-blood) most of this is adapted.

## New
- **New | Blood File** makes a file with the namespace of the files next to it, or else of the package.
- **Quotes close themselves** also for bytes, C strings, raw strings and characters: `b"`, `c"`, `r"` and `'`.
- **On Windows**, the plugin finds the `blood` that Blood's installer put into `%LOCALAPPDATA%\Programs\Blood`.

## Fixed
- **A new line** goes back to where the statement began once its brackets are closed, and is indented if the line above left one open and the closing one isn't next.
