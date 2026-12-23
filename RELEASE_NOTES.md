# 1.142

Fixes, found by a review of all the code, and by tests with huge and odd files and with hundreds of renames that Blood's compiler checked.

## Fixed
- **Rename** warns if the code would then mean another variable, or if `package.blood` names the function as its `entry`. In a text, `$a` becomes
  `${r#if}` where the new name needs it, and the names of tests stay as they are.
- **Rename** no longer changes a function together with a field of the same name, or the block in `if x > MAX { MAX }`. It warns if a mention may
  also mean something else, and if a trait or a service needs the same change.
- **Safe Delete** keeps the function that `package.blood` starts with.
- **Labels in calls**, such as `f(1, x: 2)`, lead to the fields of the last argument, as Blood reads them.
- **Types with the same name** no longer share the functions of their `impl`s.
- **Completion** no longer fails for type aliases that stand for each other, or behind a path of thousands of names.
- **Long and broken files** stay fast: functions with thousands of variables or parameters, and thousands of stray brackets, emoji or other
  characters outside strings, which now are one error and not thousands.
- **Variants in lists**, such as `let a: [Format] = [.Json]`, lead to the right enum.
- **Fields with types such as `Pair<u8, u8>`** no longer show up as two, and members don't have to be indented.
- **The compiler's errors** go away when you turn them off, and come back when you turn them on, without opening the file again.
- **Run icons** work for tests and files whose names start with `-`, and for names with `\u{+41}` or in `"""`.

## Changed
- **Code runs only in trusted projects**, also with the run icons.
- `EULA.md` and `NOTICE.md` say more exactly what runs by itself, and which parts are under other licenses.

What the plugin does is in [the notes of 1.141](https://github.com/jonnyzzz/ij-blood/releases/tag/v1.141).
