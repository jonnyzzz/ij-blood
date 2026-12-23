# 1.142

Fixes, most of them found by a review of all the code.

## Fixed
- **Rename** warns if the code would then mean another variable, or if `package.blood` names the function as its `entry`. In a text, `$a` becomes
  `${r#if}` where the new name needs it, and the names of tests stay as they are.
- **Safe Delete** keeps the function that `package.blood` starts with.
- **Labels in calls**, such as `f(1, x: 2)`, lead to the fields of the last argument, as Blood reads them.
- **Types with the same name** no longer share the functions of their `impl`s.
- **Completion** no longer fails for type aliases that stand for each other, and very long functions are highlighted fast.
- **Fields with types such as `Pair<u8, u8>`** no longer show up as two, and members don't have to be indented.
- **The compiler's errors** go away when you turn them off, and come back when you turn them on, without opening the file again.
- **Run icons** work for tests and files whose names start with `-`, and for names with `\u{+41}` or in `"""`.

## Changed
- **Code runs only in trusted projects**, also with the run icons.
- `EULA.md` and `NOTICE.md` say more exactly what runs by itself, and which parts are under other licenses.

What the plugin does is in [the notes of 1.141](https://github.com/jonnyzzz/ij-blood/releases/tag/v1.141).
