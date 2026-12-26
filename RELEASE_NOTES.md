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
