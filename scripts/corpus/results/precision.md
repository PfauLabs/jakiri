# jakiri Corpus Precision

| Rule | TP | FP | Unsure | Unlabeled | Precision | 95% Wilson CI | Repos | Slop-ready? |
|---|---:|---:|---:|---:|---:|---|---:|---|
| `exception-cause-erasure` | 20 | 0 | 0 | 0 | 1.00 | [0.84, 1.00] | 3 | no |
| `fake-implementation` | 2 | 0 | 0 | 0 | 1.00 | [0.34, 1.00] | 1 | no |
| `inert-config-field` | 3 | 0 | 0 | 0 | 1.00 | [0.44, 1.00] | 1 | no |
| `long-file` | 0 | 0 | 0 | 59 | 0.00 | [0.00, 0.00] | 0 | no |
| `overwide-contract` | 6 | 0 | 0 | 0 | 1.00 | [0.61, 1.00] | 2 | no |
| `overwide-visibility` | 39 | 1 | 0 | 446 | 0.97 | [0.87, 1.00] | 6 | yes |
| `package-cycle` | 0 | 0 | 0 | 52 | 0.00 | [0.00, 0.00] | 0 | no |
| `pass-through` | 26 | 0 | 0 | 0 | 1.00 | [0.87, 1.00] | 8 | no |
| `semantic-clone` | 42 | 2 | 0 | 0 | 0.95 | [0.85, 0.99] | 7 | yes |
| `silent-exception` | 34 | 11 | 0 | 203 | 0.76 | [0.61, 0.86] | 3 | no |
| `single-impl-abstraction` | 7 | 1 | 0 | 0 | 0.88 | [0.53, 0.98] | 5 | no |
| `time-in-test` | 44 | 2 | 0 | 189 | 0.96 | [0.85, 0.99] | 5 | yes |
| `unused-contract-member` | 6 | 0 | 0 | 0 | 1.00 | [0.61, 1.00] | 3 | no |
| `unwired-code` | 66 | 2 | 0 | 21 | 0.97 | [0.90, 0.99] | 10 | yes |
| `wide-directory` | 0 | 0 | 0 | 27 | 0.00 | [0.00, 0.00] | 0 | no |
| `write-only-state` | 39 | 0 | 0 | 0 | 1.00 | [0.91, 1.00] | 5 | yes |
