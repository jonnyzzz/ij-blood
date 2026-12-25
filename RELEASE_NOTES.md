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
