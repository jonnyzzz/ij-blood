# 1.145

Fixes for what a review of 1.144 found.

## Fixed
- **New | Blood File** keeps the whole namespace of the files next to it if a part of it is a raw identifier, as in `std.r#test`.
- **Links in the Run window** lead to the right place also in a line with an emoji before it.
- **Checks that wait for another one to end** no longer run after you turn checking off, or after a check took too long.
