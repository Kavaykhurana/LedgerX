import { defineConfig } from "@playwright/test";
export default defineConfig({
  expect: { timeout: 20000 },
  use: {
    baseURL: process.env.BASE_URL || "http://localhost:8080",
    channel: process.env.CHANNEL || undefined,
  },
  projects: [
    { name: "desktop" },
    { name: "mobile", use: { viewport: { width: 375, height: 812 } } },
  ],
});
