# AGENTS.md

Bridge (repo fold-mac-sync): apps for a Galaxy Z Fold and a Mac. `README.md` has
the layout. This repository is public: no tokens, personal data or private code.

## Pull requests

Every pull request that changes behaviour gets a list of edge cases, written by
someone other than its author, before it is merged. Docs-only ones don't need it.

1. Give a fresh model (Codex, or a clean subagent) the goal in one or two
   sentences, the diff and the repository. Leave out your reasoning, your own
   list and your worries. Ask for 5 to 10 cases that could really go wrong, each
   with the input or state and the answer the goal calls for, not the answer the
   code gives.
2. Put them in the pull request's body under `## Edge cases` as a numbered list,
   with the model that wrote them. Where the fold-review tools are available,
   also call `report_pull` and `set_edge_cases`.
3. Check the code against every case, with a test where that is practical, and
   write the actual answer beside it. Fix the code when it differs. If the
   expected answer is wrong, correct it and say why; never drop a case silently.
4. New commits need the affected cases checked again. Merge when the tests pass,
   every case holds and merging is safe.
