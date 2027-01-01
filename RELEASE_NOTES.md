# 1.153

Debugging of Blood programs, with the plugin Hexana.

## New
- **Debug for `blood run`**, on macOS and Linux: breakpoints, steps, variables, and a stop where Blood traps. Choose **Debug** in the menu of the icon
  next to `main`. This needs the plugin [Hexana](https://plugins.jetbrains.com/plugin/29090) in a version after 0.22, and `lldb-dap`. The README lists
  the limits: some values can be wrong. Debugging hasn't been tried on Linux yet.
- **Set Up Blood Debugging…** in the same menu and in Find Action says what is missing for that, and helps to install it. You can hide it for good. It isn't there
  in Android Studio 2026.2 and on Windows, which can't debug Blood.

# 1.152

From a service to what provides it, tests that Blood took from its cache, and safer refactorings.

## New
- **Go to what provides a service:** the icon at `needs` and at each service, or **Navigate | Related Symbol** at any usage, lists its layers, the
  bundles with them, and each `provide` in the project. There may be many, and the nearest come first.
- **Tests from Blood's cache** have a gray check mark in the gutter instead of a green one: they passed before with the same code, so Blood didn't run
  them again. The output says how many these were.
- **Less red while you type:** the line that you write shows its errors after a moment without typing, and an error about a comment or an empty body
  waits as well. So does a call whose arguments you haven't written yet. Errors on other lines stay.
- **Implement Trait** starts at the struct or the enum now, and asks only for the trait. It leaves out those that the type has already, also
  from `@derive`, and offers Blood's own too, such as `Hash`. Before, it started at the trait, and its list also had types such as `u8`.
- Go to Implementation finds layers that take all functions from their service.

![A list with the layers of a service and the places that provide it](https://raw.githubusercontent.com/jonnyzzz/ij-blood/main/docs/screenshots/providers.gif)

![After a change in one test, the two others have a gray check mark](https://raw.githubusercontent.com/jonnyzzz/ij-blood/main/docs/screenshots/cached-tests.gif)

![A `match` gets its arms from a fix, and nothing is red on the way](https://raw.githubusercontent.com/jonnyzzz/ij-blood/main/docs/screenshots/typing.gif)

## Fixed
- **Introduce Variable** and **Extract Function** saw no change in a call with type arguments, such as `p.next<u8>(0)`, and Introduce Variable could
  swap two calls of a service. They now say why they can't.
- **Change Signature** warns before it removes a text with a call in it, such as `"${next()}"`. It gives calls the default value that a parameter loses,
  keeps the spaces in a default text, and writes names such as `r#if` in full.
- **Rename** and Go to Declaration mixed up the `x` of `f(|x| x, x)`, and the variants of two enums behind a comparison in the same call.
- **Extract Function** refuses a parameter of the type `Self`, which has no meaning outside.
- **Implement Trait** for a type such as `Box<T: Bound<u8>>` wrote a part of the type into the `impl`.
- The fix of `blood lint` for `fails { a.E, b.E }` could remove the wrong one, and renamed a variable that is used by now.
- A check of an old text stops when you type on, and the line that says why Blood can't check a package shows only for that package.
- For an error that nobody handles, passing it on with `?` is the first fix again, above `try` and `catch`.
- The tree of tests shows tests that weren't there when the run began, and stops a run that prints too much for the memory of the IDE.
- Two type aliases that stand for each other, and calls with thousands of arguments, no longer keep the IDE busy.

# 1.151

Typing Blood: completion that fits the place, fixes for common errors, types in gray, templates, and help with `package.blood`.

## New
- **Completion offers only what Blood takes at that place.** There are only services in `needs { }`, only errors in `fails { }`, only traits behind `impl`,
  only types behind a `:`, and no `else` where none can stand. Before, most places had the same list of all names and keywords.
- **The likely ones come first** in `needs` and `fails`: what the function's code uses, then what most signatures in the project and the library have.
- **`needs`, `fails` and the other clauses** are offered behind the parameters or the result, in the order that Blood wants, and come with their braces.
- **The arms of a `match`** that are still missing are offered with their fields, such as `.Some { value } => `.
- **`needs` and `fails` have a color of their own**, in light and dark. You can change it in the color settings.
- **All that `needs` and `fails` lack is underlined at once**, each at its own line and with a fix for only that. The compiler tells only of the
  first one.
- **Change to a name that exists**, if the compiler suggests one for an unknown name.
- **Fixes for more errors**, each for only that one: add the missing arms of a `match` or a missing field, convert a number with `.to_u64()` and the
  like, take a parameter by `move` or add `.clone()`, and handle an error with `try` and `catch`.
- **The types of variables in gray**, such as `let count: u64 = lines.len()`, where the code doesn't say them. **Settings | Editor | Inlay Hints** turns
  them off.
- **Templates.** `list.for` and Tab makes a loop, and `way.match` a `match` with all arms. There are also `.let`, `.if`, `.try`, `.return` and `.not`, and
  `main`, `pfn`, `tst`, `iter` and `fori` for new code.
- **Completion in `package.blood` and `workspace.blood`:** the fields, and Blood's own packages together with the access they need. The icon next to
  `Package` runs `blood pkg lock` and other commands.
- **Why there are no errors.** If Blood can't check the code, a line above it says why, such as a mistake in `package.blood`, a dependency that
  isn't locked, or a version of Blood that isn't installed. Before, the errors just went away.

## Fixed
- Errors about an unknown name, field or function underline that name, and not the `std` or the variable in front of it.
- `std.Log` had a wrong path in lists, `std.log.std.Log`.
- A word such as `ne`, which becomes `needs`, isn't underlined while you type it.

# 1.150

Implement Trait, Extract Function, Change Signature, Call Hierarchy, the warnings of `blood lint`, and New Project.

## New
- **Implement Trait.** Press **Alt+Enter** on a trait, and choose a type, and whether the `impl` goes to the same file or to a new one. It gets all functions
  that the trait has no code for. In an `impl` that lacks some, **Implement missing functions** adds them.
- **Go to Implementation** leads from a trait, a service or one of their functions to what implements it.
- **Extract Function** turns selected code into a function of its own, with the parameters, results, `needs` and `fails` that it takes.
  It says why if that isn't possible.
- **Change Signature** adds, removes, reorders and renames parameters, together with all calls and implementations.
- **Call Hierarchy** shows who calls a function, and what it calls.
- **Warnings of `blood lint`** in the editor, with fixes for the simple ones. You can turn them off in the settings.
- **New Project | Blood** makes a program, a library or a workspace.
- **Parameter Info** shows a function's parameters while you type its arguments, also after completion.
- **Both sides of a failed `==`** in the tree of tests, for numbers and strings, with a link that compares them.
- **Enter in a comment** goes on with `///` or `//` in the next line.

![Implement Trait writes an implementation in a new file](https://raw.githubusercontent.com/jonnyzzz/ij-blood/main/docs/screenshots/implement-trait.gif)

![A loop becomes a function, and Call Hierarchy shows who calls it](https://raw.githubusercontent.com/jonnyzzz/ij-blood/main/docs/screenshots/extract-function.gif)

![Parameters shown while one types the arguments](https://raw.githubusercontent.com/jonnyzzz/ij-blood/main/docs/screenshots/parameter-info.gif)

## Fixed
- Errors that the compiler reports for a whole function didn't show. Such errors now underline the function's name, and not the comment above it.
- Parameters behind one with a closure type, such as `f: |A, B| -> C`, had no type. Thanks to [@huughjjnm](https://github.com/huughjjnm)!
- A path of thousands of names, such as `a.b.b.b`, slowed the editor down.

# 1.149

Go to Declaration, completion and usages know the types of more expressions.

## New
- **Types of expressions.** The plugin now knows what `(a + 1)`, `a < b`, `if a { b } else { c }`, `match`, `[a, b]`, `(a, b)`, `try f()`, `b"text"`
  and `html"<p>"` are, and the variables of `for i in 0..n`. So `(len - 1).to_u32()` leads to `std.u32` or `std.u64`, as it should, and not to
  a type of some package with a function of the same name.
- **Functions of vectors**, such as `to_array` for a `simd<f32, 4>`.
- **Introduce Variable asks before it takes a name that is in use**, since code below would then mean the new variable.

## Fixed
- In a `match` arm such as `1 => f<A, B>(n)`, the comma ended the arm, and `n` was seen as a new variable.
- `f()?` lost its `Option` if `f` may also fail. There, the `?` is only for the error.

# 1.148

Introduce Variable, and fixes for missing effects and errors.

## New
- **Fixes for a signature that lacks something.** When the compiler says that a function uses a service or raises an error that its signature
  doesn't name, **Alt+Enter** adds it to `needs` or `fails`, and puts a `?` behind the call if there is none.
- **Introduce Variable** puts the selected expression, or one at the caret, into a `let` in front of its statement. If that would change when or
  whether the code runs, such as behind `&&`, it says so and changes nothing.

![Introduce Variable puts a call and a condition into variables](https://raw.githubusercontent.com/jonnyzzz/ij-blood/main/docs/screenshots/introduce-variable.gif)

![Two fixes complete the signature of a function that reads a file](https://raw.githubusercontent.com/jonnyzzz/ij-blood/main/docs/screenshots/effects.gif)

## Fixed
- After `if at < from { .. }`, and the same with `quote` or `try` as a variable, code further down could be seen as part of the `if`.
- In a closure with a written type, such as `|a: u8| -> Point { x }`, Rename took `x` for a field.

# 1.147

The compiler's errors while you type.

## New
- **The compiler's errors appear while you type**, before the file is saved. Blood checks a copy of the package or the workspace for that, so your
  files stay as they are. Projects in which that takes over 3 seconds are checked only when a file is saved, as before. You can turn it
  off in **Settings | Languages & Frameworks | Blood**.

## Fixed
- **In a workspace, the compiler's errors were missing.** Now they are shown there too.

# 1.146

The results of tests as a tree.

## New
- **A tree of tests** in the Run window, by namespaces. A double click leads to the test, and **Rerun Failed Tests** runs only those that failed.
- **The icons in the gutter show which tests passed**, and one next to the namespace runs all tests of the file.

Blood reports results only when all tests have ended, so they appear together. The Run window says so while you wait, with a link to
[the request for live results](https://github.com/anomalyco/blood/issues/5811).

# 1.145

Fixes for what a review of 1.144 found.

## Fixed
- **New | Blood File** keeps the whole namespace of the files next to it if a part of it is a raw identifier, as in `std.r#test`.
- **Links in the Run window** lead to the right place also in a line with an emoji before it.
- **Checks that wait for another one to end** no longer run after you turn checking off, or after a check took too long.
