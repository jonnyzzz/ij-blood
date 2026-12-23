# 1.143

**Rename** changes all that belongs together, and says what a new name would break. Blood's compiler checked hundreds of random renames in Blood's own packages.

## New
- **Rename a function of a trait or a service** together with all that implement it, and with all calls. It works from each of these places.
- **Rename warns if the new name is taken** in the same namespace or type, if a variable would hide it, or if other code would then mean the renamed one.
- **Find Usages** of such a function includes the usages of what implements it.

## Fixed
- **Rename** warns if a name is also in code that `@derive` makes, and if a mention is of a value whose type the plugin doesn't know.
- **Rename** leaves fields alone that only look like a trait's function.
- **The type of `a.clone()`** is that of `a`, for completion and navigation too.
