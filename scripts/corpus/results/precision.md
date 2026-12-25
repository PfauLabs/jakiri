# jakiri Corpus Precision

| Rule | TP | FP | Unsure | Unlabeled | Precision | 95% Wilson CI | Repos | Slop-ready? |
|---|---:|---:|---:|---:|---:|---|---:|---|
| `constant-parameter` | 37 | 0 | 0 | 0 | 1.00 | [0.91, 1.00] | 11 | yes |
| `exception-cause-erasure` | 20 | 0 | 0 | 0 | 1.00 | [0.84, 1.00] | 3 | no |
| `fake-implementation` | 2 | 0 | 0 | 0 | 1.00 | [0.34, 1.00] | 1 | no |
| `impossible-condition` | 6 | 2 | 0 | 0 | 0.75 | [0.41, 0.93] | 5 | no |
| `incomplete-mapping` | 8 | 1 | 1 | 0 | 0.89 | [0.57, 0.98] | 1 | no |
| `inconsistent-lock` | 1 | 0 | 0 | 0 | 1.00 | [0.21, 1.00] | 1 | no |
| `ineffective-annotation` | 8 | 0 | 0 | 0 | 1.00 | [0.68, 1.00] | 3 | no |
| `inert-config-field` | 3 | 0 | 0 | 0 | 1.00 | [0.44, 1.00] | 1 | no |
| `log-placeholders` | 1 | 0 | 0 | 0 | 1.00 | [0.21, 1.00] | 1 | no |
| `long-file` | 0 | 0 | 0 | 59 | 0.00 | [0.00, 0.00] | 0 | no |
| `lossy-copy` | 6 | 2 | 0 | 0 | 0.75 | [0.41, 0.93] | 2 | no |
| `lost-update` | 2 | 0 | 0 | 0 | 1.00 | [0.34, 1.00] | 1 | no |
| `missing-timeout` | 3 | 0 | 0 | 0 | 1.00 | [0.44, 1.00] | 1 | no |
| `never-assigned-field` | 1 | 0 | 0 | 0 | 1.00 | [0.21, 1.00] | 1 | no |
| `overwide-contract` | 6 | 0 | 0 | 0 | 1.00 | [0.61, 1.00] | 2 | no |
| `overwide-visibility` | 39 | 1 | 0 | 446 | 0.97 | [0.87, 1.00] | 6 | yes |
| `package-cycle` | 0 | 0 | 0 | 52 | 0.00 | [0.00, 0.00] | 0 | no |
| `pass-through` | 26 | 0 | 0 | 0 | 1.00 | [0.87, 1.00] | 8 | no |
| `repeated-logic` | 22 | 2 | 0 | 2 | 0.92 | [0.74, 0.98] | 13 | no |
| `semantic-clone` | 96 | 2 | 0 | 2 | 0.98 | [0.93, 0.99] | 14 | yes |
| `silent-exception` | 34 | 11 | 0 | 203 | 0.76 | [0.61, 0.86] | 3 | no |
| `single-impl-abstraction` | 7 | 1 | 0 | 0 | 0.88 | [0.53, 0.98] | 5 | no |
| `skipped-test` | 2 | 0 | 0 | 0 | 1.00 | [0.34, 1.00] | 2 | no |
| `test-only-code` | 48 | 5 | 0 | 0 | 0.91 | [0.80, 0.96] | 13 | yes |
| `test-without-subject` | 2 | 1 | 0 | 0 | 0.67 | [0.21, 0.94] | 3 | no |
| `time-in-test` | 44 | 2 | 0 | 189 | 0.96 | [0.85, 0.99] | 5 | yes |
| `unclosed-resource` | 11 | 0 | 0 | 0 | 1.00 | [0.74, 1.00] | 3 | no |
| `unproduced-variant` | 16 | 0 | 0 | 0 | 1.00 | [0.81, 1.00] | 2 | no |
| `unprotected-schedule` | 1 | 0 | 0 | 0 | 1.00 | [0.21, 1.00] | 1 | no |
| `unread-property` | 41 | 4 | 0 | 0 | 0.91 | [0.79, 0.96] | 11 | yes |
| `unused-contract-member` | 6 | 0 | 0 | 0 | 1.00 | [0.61, 1.00] | 3 | no |
| `unused-result` | 1 | 0 | 0 | 0 | 1.00 | [0.21, 1.00] | 1 | no |
| `unwired-code` | 66 | 2 | 0 | 21 | 0.97 | [0.90, 0.99] | 10 | yes |
| `wide-directory` | 0 | 0 | 0 | 27 | 0.00 | [0.00, 0.00] | 0 | no |
| `write-only-state` | 39 | 0 | 0 | 0 | 1.00 | [0.91, 1.00] | 5 | yes |
| `wrong-delegate` | 2 | 0 | 0 | 0 | 1.00 | [0.34, 1.00] | 2 | no |

## Held-out repositories

Never seen before the build was frozen; labels are for what that build reported.

| Rule | TP | FP | Unsure | Unlabeled | Precision | 95% Wilson CI | Repos | Slop-ready? |
|---|---:|---:|---:|---:|---:|---|---:|---|
| `call-in-transaction` | 5 | 9 | 0 | 0 | 0.36 | [0.16, 0.61] | 4 | no |
| `call-under-lock` | 1 | 1 | 0 | 0 | 0.50 | [0.09, 0.91] | 2 | no |
| `cascade-to-shared` | 3 | 0 | 0 | 0 | 1.00 | [0.44, 1.00] | 1 | no |
| `constant-parameter` | 16 | 1 | 0 | 0 | 0.94 | [0.73, 0.99] | 10 | no |
| `growing-collection` | 0 | 1 | 0 | 0 | 0.00 | [0.00, 0.79] | 1 | no |
| `hardcoded-secret` | 0 | 1 | 0 | 0 | 0.00 | [0.00, 0.79] | 1 | no |
| `immutable-modified` | 2 | 3 | 0 | 0 | 0.40 | [0.12, 0.77] | 4 | no |
| `impossible-condition` | 6 | 5 | 0 | 0 | 0.55 | [0.28, 0.79] | 9 | no |
| `incomplete-cache-key` | 0 | 1 | 0 | 0 | 0.00 | [0.00, 0.79] | 1 | no |
| `incomplete-mapping` | 0 | 2 | 0 | 0 | 0.00 | [0.00, 0.66] | 1 | no |
| `inconsistent-lock` | 2 | 4 | 0 | 0 | 0.33 | [0.10, 0.70] | 4 | no |
| `ineffective-annotation` | 9 | 0 | 0 | 0 | 1.00 | [0.70, 1.00] | 5 | no |
| `load-all` | 1 | 1 | 0 | 0 | 0.50 | [0.09, 0.91] | 1 | no |
| `log-placeholders` | 4 | 2 | 0 | 0 | 0.67 | [0.30, 0.90] | 3 | no |
| `missing-message` | 1 | 0 | 0 | 0 | 1.00 | [0.21, 1.00] | 1 | no |
| `missing-template` | 3 | 0 | 0 | 0 | 1.00 | [0.44, 1.00] | 1 | no |
| `missing-timeout` | 56 | 1 | 0 | 0 | 0.98 | [0.91, 1.00] | 11 | yes |
| `never-assigned-field` | 4 | 0 | 0 | 0 | 1.00 | [0.51, 1.00] | 2 | no |
| `never-equal-comparator` | 1 | 0 | 0 | 0 | 1.00 | [0.21, 1.00] | 1 | no |
| `path-traversal` | 0 | 7 | 0 | 0 | 0.00 | [0.00, 0.35] | 3 | no |
| `query-in-loop` | 54 | 8 | 0 | 0 | 0.87 | [0.77, 0.93] | 3 | yes |
| `racy-insert` | 0 | 1 | 0 | 0 | 0.00 | [0.00, 0.79] | 1 | no |
| `read-only-write` | 0 | 1 | 0 | 0 | 0.00 | [0.00, 0.79] | 1 | no |
| `repeated-logic` | 18 | 0 | 0 | 0 | 1.00 | [0.82, 1.00] | 9 | no |
| `request-forgery` | 0 | 1 | 0 | 0 | 0.00 | [0.00, 0.79] | 1 | no |
| `secret-in-response` | 0 | 1 | 0 | 0 | 0.00 | [0.00, 0.79] | 1 | no |
| `semantic-clone` | 16 | 0 | 0 | 0 | 1.00 | [0.81, 1.00] | 8 | no |
| `shared-unsafe-object` | 5 | 2 | 0 | 0 | 0.71 | [0.36, 0.92] | 4 | no |
| `skipped-test` | 1 | 3 | 0 | 0 | 0.25 | [0.05, 0.70] | 3 | no |
| `stuck-process` | 0 | 1 | 0 | 0 | 0.00 | [0.00, 0.79] | 1 | no |
| `test-only-code` | 50 | 10 | 0 | 0 | 0.83 | [0.72, 0.91] | 29 | yes |
| `test-without-subject` | 6 | 1 | 0 | 0 | 0.86 | [0.49, 0.97] | 4 | no |
| `unchecked-constraints` | 1 | 0 | 0 | 0 | 1.00 | [0.21, 1.00] | 1 | no |
| `unchecked-status` | 0 | 1 | 0 | 0 | 0.00 | [0.00, 0.79] | 1 | no |
| `unclosed-resource` | 11 | 129 | 0 | 0 | 0.08 | [0.04, 0.14] | 10 | no |
| `uninjected-instance` | 0 | 1 | 0 | 0 | 0.00 | [0.00, 0.79] | 1 | no |
| `unknown-config-key` | 0 | 6 | 0 | 0 | 0.00 | [0.00, 0.39] | 2 | no |
| `unproduced-variant` | 10 | 1 | 0 | 0 | 0.91 | [0.62, 0.98] | 5 | no |
| `unprotected-schedule` | 0 | 3 | 0 | 0 | 0.00 | [0.00, 0.56] | 1 | no |
| `unread-property` | 50 | 10 | 0 | 0 | 0.83 | [0.72, 0.91] | 17 | yes |
| `unused-result` | 0 | 1 | 0 | 0 | 0.00 | [0.00, 0.79] | 1 | no |
| `weak-password-hash` | 0 | 4 | 0 | 0 | 0.00 | [0.00, 0.49] | 4 | no |
