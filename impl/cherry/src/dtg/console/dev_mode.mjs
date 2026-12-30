// Overridden to `true` only by `impl/cherry/scripts/dev-harness.mjs` for the
// `repl-cherry` `http://127.0.0.1` console workbench; remains `false` in
// production MV3 bundles so `esbuild` dead-code-eliminates `dev_fake`.
export const devHarness = false;
