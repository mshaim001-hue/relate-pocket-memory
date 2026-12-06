import { defineConfig } from "vitest/config";

export default defineConfig({
  test: {
    environment: "node",
    include: ["test/**/*.test.ts"],
    // The sign-in tests start `wrangler dev` once for the whole file.
    hookTimeout: 120_000,
    testTimeout: 30_000,
  },
});
