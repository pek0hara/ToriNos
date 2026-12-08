// Secrets are not in wrangler.jsonc, so `wrangler types` does not know them.
interface Env {
  /** Firebase service account JSON (wrangler secret put FCM_SERVICE_ACCOUNT). */
  FCM_SERVICE_ACCOUNT?: string;
  /** Bearer token for GET /v1/admin/stats (wrangler secret put ADMIN_TOKEN). */
  ADMIN_TOKEN?: string;
}
