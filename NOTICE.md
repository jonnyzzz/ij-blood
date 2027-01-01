# Blood Language Plugin

Copyright 2026 Eugene Petrenko, https://jonnyzzz.com  
Licensed under the Apache License, Version 2.0

https://github.com/jonnyzzz/ij-blood

This is an unofficial plugin for Blood, and isn't affiliated with or endorsed by Anomaly, which develops Blood.

## Blood

https://blood-lang.org, https://github.com/anomalyco/blood

Blood is open-source software by Anomaly, under the MIT License below.

- src/test/testData/blood has unmodified copies of the examples of Blood's skill, from skills/blood/examples in Blood's repository.
  They are used by the tests, and are no part of the plugin that is built.
- The plugin's lexer and parser were written for the plugin, and follow the rules in Blood's compiler and documentation.
- The plugin includes neither Blood's compiler nor its standard library. It uses those that the user has installed.

```
MIT License

Copyright (c) 2026 Anomaly

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## rattle-intellij-plugin

https://github.com/ptmt/rattle-intellij-plugin, by Dima Loktev, https://github.com/ptmt

`run/Run.kt` is adapted from it, under this license:

```
MIT License

Copyright (c) 2026 Dima Loktev

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## idea-blood

https://github.com/mhartington/idea-blood, by Mike Hartington, https://github.com/mhartington

`features/NewFile.kt`, and `QuoteHandler` and `SourceIndents` in `Editing.kt` are in part adapted from it, under this license:

```
MIT License

Copyright (c) 2026 Mike Hartington

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## Hexana

https://github.com/JetBrains/hexana, by JetBrains, https://github.com/JetBrains

Some tests of Debug are adapted from those in Hexana's `idea-plugin/src/test/kotlin/org/jetbrains/hexana/debugger`, and changed.
They are no part of the plugin that is built. Hexana's source code is under the Apache License 2.0, whose text is in [LICENSE.md](LICENSE.md).

In `src/test/kotlin/com/jonnyzzz/blood`:

- `DebugTestCase.kt` from `NativeDebugTestCase.kt`
- `RealDebuggerTest.kt` from `NativeDebugLiveTest.kt` and `NativeDebugTestCase.kt`
- `DebugTest.kt` in part from `NativeDebugRunnerTest.kt`
- `PartsTest.kt` in part from `NativeDebugDescriptorTest.kt`
