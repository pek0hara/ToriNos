import { generateKeyPairSync } from "node:crypto";
import { cloudflareTest } from "@cloudflare/vitest-plugin";
import { defineConfig } from "vitest/config";

// A throwaway service account so the watcher can sign FCM token requests in tests.
const { privateKey } = generateKeyPairSync("rsa", { modulusLength: 2048 });
const TEST_SERVICE_ACCOUNT = JSON.stringify({
  project_id: "torinos-test",
  client_email: "push@torinos-test.iam.gserviceaccount.com",
  private_key: privateKey.export({ type: "pkcs8", format: "pem" }),
  token_uri: "https://oauth2.googleapis.com/token",
});

export default defineConfig({
  test: {
    projects: [
      { test: { name: "unit", include: ["test/*.test.ts"] } },
      {
        plugins: [
          cloudflareTest({
            wrangler: { configPath: "./wrangler.jsonc" },
            miniflare: {
              bindings: {
                FCM_SERVICE_ACCOUNT: TEST_SERVICE_ACCOUNT,
                ADMIN_TOKEN: "test-admin",
                RELAY_URLS: "wss://relay-a.test,wss://relay-b.test",
              },
            },
          }),
        ],
        test: { name: "workers", include: ["test/workers/*.test.ts"] },
      },
    ],
  },
});
