import { defineConfig } from "@neon/config/v1";

export default defineConfig({
  buckets: {
    "drg-ad-clips": {
      access: "private",
    },
  },
  functions: {
    api: {
      name: "Driggy API",
      source: "src/index.ts",
      env: {
        AI_API_KEY: { value: process.env.AI_API_KEY, required: false },
        ADMIN_SECRET: { value: process.env.ADMIN_SECRET, required: false },
        RELAY_SHARED_SECRET: { value: process.env.RELAY_SHARED_SECRET, required: false },
      },
    },
  },
});
