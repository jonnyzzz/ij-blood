# Contributing to the Blood Language Plugin

Contributions to the "Blood Language" plugin are welcome: fixes, features, tests and documentation.

## Before you start

1. **Look for an issue** among the [open ones](https://github.com/jonnyzzz/ij-blood/issues).
2. **Open one first** for anything but a small change, and say what you plan to do. That avoids double work, and lets us
   agree on the approach early.
3. **Fork the repository**, and make a branch from `main`.
4. **Read the [Contributor License Agreement](#contributor-license-agreement)** below. By opening a pull request you accept
   it. It assigns the copyright in what is merged to the project's owner or, where the law doesn't allow that, gives a license.

## Pull requests

- **Describe the change:** what it does and why, with the issue it is for, such as "Fixes #12".
- **Add tests.** A fix needs a test that fails without it. For a problem with a Blood file, use the smallest code
  that shows it.
- **Keep to one change** in each pull request, and don't mix refactoring with features.
- **Name the source and the license** of any code that you didn't write, also of examples for the tests, and add it to
  [NOTICE.md](NOTICE.md).
- **Run the checks** before you send it: `./gradlew check`. GitHub runs them too, along with the Plugin Verifier and the
  parser on all of Blood's sources.

The [README](README.md#building) says how to build, run and test the plugin, and how to update a dependency and its checksum.
[docs/development.md](docs/development.md) says how the code is organized, and which test to add to.
The plugin uses only the IntelliJ Platform's own API, so that it works in every IDE, and needs JDK 21 to build.

## Reporting a problem

For a security problem, see [SECURITY.md](SECURITY.md) first. For all others, please
[open an issue](https://github.com/jonnyzzz/ij-blood/issues/new) with:

- what you did, what you expected, and what happened instead
- a small piece of Blood code that shows it. Issues are public, so leave out anything confidential
- the versions of the plugin, the IDE and the operating system
- the error from **Help | Show Log**, if there is one

For a feature, say what you need it for, and not just how it should work.

---

## Contributor License Agreement

*Version 1.0, effective 2026-12-23*

This Contributor License Agreement ("Agreement") covers all present and future
Contributions You make to the "Blood Language" plugin. You need to accept it only once; it applies to
every Contribution You submit after acceptance.

### 1. Definitions

"Contribution" means any original work of authorship intentionally submitted by You for
inclusion in the "Blood Language" plugin. This includes patches, code, documentation, tests, scenarios,
configuration, and other materials intentionally submitted for incorporation through
project-managed channels (pull requests, issue trackers, code review comments, or other
written or electronic communication). General discussion, bug reports, feature requests,
design feedback, and support questions are not Contributions unless You clearly state that
accompanying material is submitted for incorporation. Communications that are conspicuously
marked or otherwise designated in writing as "Not a Contribution" are excluded.

"You" (or "Your") means the individual contributor accepting this Agreement in a personal
capacity. Section 6(d) says what applies if a company, employer, or other legal entity owns
or may own rights in a Contribution.

"Project Owner" means Eugene Petrenko (@jonnyzzz, [jonnyzzz.com](https://jonnyzzz.com)), or a successor steward of the
"Blood Language" plugin project that receives this Agreement and the rights granted under it by written
transfer. If stewardship of the project changes, the transfer will be announced publicly
before new Contributions are accepted under this Agreement.

### 2. Acceptance

By submitting a pull request to this repository, You indicate that You have read and agree
to this Agreement. Electronic acceptance of this Agreement is intended to have the same
legal effect as a handwritten signature to the fullest extent permitted by applicable law.
The Project Owner may ask You to confirm Your acceptance before merging a pull request. If a pull request contains commits from multiple
authors, each author must independently accept this Agreement.

### 3. Pre-Acceptance License and Copyright Assignment

From the time You submit a Contribution, You grant the Project Owner a limited,
non-exclusive, worldwide, royalty-free license to review, reproduce, run, test, internally
modify, and prepare internal evaluation copies of that Contribution solely as reasonably
necessary to evaluate, discuss, and decide whether to accept it.

If the Project Owner accepts the Contribution for inclusion in the "Blood Language" plugin – whether as
submitted or in modified form, and whether by merge, squash, cherry-pick, direct commit,
or other incorporation into the repository or released materials – You assign to the
Project Owner, to the maximum extent permitted by applicable law, all right, title, and
interest that You own in the copyright of the portion of the Contribution that is actually
incorporated into the "Blood Language" plugin, whether directly or in modified form.

Where such assignment is not effective under applicable law, You instead grant the Project
Owner a perpetual, worldwide, irrevocable, royalty-free, transferable, sublicensable
license to use, reproduce, modify, prepare derivative works of, publicly display, publicly
perform, distribute, sublicense, enforce, and relicense the Contribution and any derivative
works thereof, in any form and for any purpose.

Where assignment is effective, the Project Owner grants You back a perpetual, worldwide,
non-exclusive, no-charge, royalty-free license to use Your Contribution in any way, so You
may continue to use Your own work without restriction.

At the Project Owner's reasonable request and expense, You will execute and deliver further
documents reasonably necessary to confirm, record, or perfect the assignment or fallback
license described in this Section.

### 4. Patent License

You grant the Project Owner and recipients of software distributed by the Project Owner a
perpetual, worldwide, non-exclusive, no-charge, royalty-free, irrevocable (except as stated
in this section) patent license to make, have made, use, offer to sell, sell, import, and
otherwise transfer Your Contribution, where such license applies only to patent claims
licensable by You that are necessarily infringed by Your Contribution alone or by
combination of Your Contribution with the project to which it was submitted. If any entity
institutes patent litigation against You or any other entity (including a cross-claim or
counterclaim in a lawsuit) alleging that Your Contribution or the work to which it was
submitted constitutes direct or contributory patent infringement, then any patent licenses
granted to that entity under this Agreement for that Contribution or work terminate as of
the date such litigation is filed.

### 5. Attribution

Unless You request otherwise before acceptance, the Project Owner may credit You as a
contributor in contributor lists, release notes, documentation, and the project website.
To opt out of project-maintained public acknowledgements, or to request a preferred display
name, notify the Project Owner before the Contribution is accepted for inclusion – in a
comment on the pull request. Each contributor, including
co-authors, may make their own attribution request. The Project Owner will apply that
preference to future release notes, contributor lists, website acknowledgements, and other
maintained materials under the Project Owner's control, but cannot alter public Git history,
commit metadata, discussion records, or third-party mirrors already visible on the hosting
platform.

### 6. Representations

You represent that:

(a) You are the original author of the Contribution, or You have sufficient rights to
    submit the Contribution under the terms of this Agreement.

(b) You are legally entitled to grant the rights in this Agreement and You have disclosed
    any third-party license, patent, trademark, or other restriction of which You are
    personally aware that applies to any part of the Contribution.

(c) If Your Contribution includes material subject to a third-party license, You have
    clearly identified that material and its license terms in the Contribution.

(d) If Your employer or another legal entity owns or may own rights in the Contribution,
    You may submit it only if You have written authorization from that entity that is
    sufficient to allow this Agreement, or if an authorized signer for that entity has
    executed a separate corporate contributor agreement acceptable to the Project Owner.
    Open an issue to ask for the corporate agreement.

(e) To Your knowledge, submitting the Contribution does not breach any confidentiality
    obligation, employment duty, or other agreement binding on You.

You agree to notify the Project Owner promptly if You become aware of any facts or
circumstances that would make the representations in this Agreement inaccurate in any
respect.

### 7. Project License

Accepted Contributions may be distributed as part of the "Blood Language" plugin under the Apache
License 2.0. Because Section 3 assigns copyright in accepted Contributions, or grants the
fallback license described there where assignment is ineffective, the Project Owner may also
distribute, sublicense, or relicense accepted Contributions under other open-source or
proprietary terms.

### 8. No Warranty, No Support

You are not expected to provide support for Your Contributions unless You choose to do so.
Unless required by applicable law or agreed to in writing, You provide Contributions on an
"AS IS" basis, without warranties or conditions of any kind, express or implied, including
title, non-infringement, merchantability, or fitness for a particular purpose.

### 9. Moral Rights

To the maximum extent permitted by applicable law, You waive and agree not to assert any
moral rights You may have in Your Contribution against the Project Owner or recipients of
software distributed by the Project Owner.

### 10. No Obligation

The Project Owner is under no obligation to accept, merge, or use Your Contribution.
Submission of a Contribution does not create any obligation or expectation of inclusion.

### 11. General

If any provision of this Agreement is held unenforceable, the remaining provisions will
remain in effect to the fullest extent permitted by applicable law.

---

By submitting a Contribution to this repository, You acknowledge that You have read and
agree to the terms of this Contributor License Agreement.

*The "Blood Language" plugin is maintained by Eugene Petrenko, [jonnyzzz.com](https://jonnyzzz.com).*
