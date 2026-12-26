# Security

Fixes go into the next version, so please check first that you have the
[latest one](https://plugins.jetbrains.com/plugin/37676-blood-language).

## Reporting a vulnerability

Issues are public, so please don't describe the vulnerability in one.
[Open an issue](https://github.com/jonnyzzz/ij-blood/issues/new) that says only that you have found a security problem, and we will agree there on
a private way to send the details.

Problems of the language or its compiler belong to [Blood](https://github.com/anomalyco/blood).

## What the plugin runs

- It runs `blood` only in projects that you trust: `blood check` while you type and when a file is opened or saved, which you can turn off in the settings, `blood map`
  and `blood show` to read the standard library, and what you start yourself with the icons in the gutter.
- `blood` itself may read, build and run the code of the project. Don't trust a project whose code you wouldn't run.
