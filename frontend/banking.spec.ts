import { test, expect } from "@playwright/test";
import { randomUUID } from "node:crypto";
test("register, fund, reject overdraft, transfer, refund, export and sign out", async ({
  page,
}) => {
  await page.goto("/");
  const click = (name: string) =>
    page.getByRole("button", { name, exact: true }).click();
  const fill = (name: string, value: string) =>
    page.getByLabel(name).fill(value);
  await click("Create a profile");
  await fill("Email", randomUUID() + "@example.com");
  await fill("Password", randomUUID());
  await page.route("**/api/accounts", route => route.abort(), { times: 1 });
  await click("Register");
  await expect(page.getByRole("alert")).toContainText("Couldn’t load");
  await expect(page.locator(".hero")).toHaveCount(0);
  await click("Try again");
  await click("Open your first account");
  await fill("Name", "Everyday");
  await click("Confirm");
  await click("New account");
  await fill("Name", "Savings");
  await click("Confirm");
  const savings = page.getByRole("button", { name: /Savings/ });
  const id = await savings.locator("small").innerText();
  await click("Deposit");
  await fill("Amount", "120.55");
  await click("Confirm");
  await expect(page.locator(".hero h2")).toHaveText("₹120.55");
  await click("Withdrawal");
  await fill("Amount", "200");
  await click("Confirm");
  await expect(page.getByRole("alert")).toBeVisible();
  await page.keyboard.press("Escape");
  await expect(page.getByRole("alert")).toHaveCount(0);
  const keys: string[] = [];
  page.on("request", request => {
    if (request.url().endsWith("/api/payments") && request.method() === "POST")
      keys.push(request.headers()["idempotency-key"]);
  });
  await page.route("**/api/payments", route => route.abort(), { times: 1 });
  await click("Transfer");
  await fill("Destination account ID", id);
  await fill("Amount", "20");
  await click("Confirm");
  await expect(page.getByRole("alert")).toBeVisible();
  await page.keyboard.press("Escape");
  await click("Activity");
  await Promise.all([page.waitForEvent("download"), click("Full statement")]);
  await click("Overview");
  await click("Transfer");
  await fill("Destination account ID", id);
  await fill("Amount", "20");
  await click("Confirm");
  await expect(savings).toContainText("₹20.00");
  expect(keys).toHaveLength(2);
  expect(keys[1]).toBe(keys[0]);
  if (process.env.CAPTURE) await page.screenshot({path: "../docs/" + (test.info().project.name === "mobile" ? "mobile" : "dashboard") + ".png", fullPage:true});
  await page
    .locator(".row")
    .filter({ hasText: "Transfer" })
    .getByRole("button")
    .click();
  await click("Refund");
  await click("Confirm");
  await expect(savings).toContainText("₹0.00");
  await page.reload();
  await expect(page.locator(".hero h2")).toHaveText("₹120.55");
  expect(
    await page.evaluate(
      () => document.documentElement.scrollWidth <= innerWidth,
    ),
  ).toBeTruthy();
  await savings.click();
  await expect(page.getByLabel("Filter account")).toHaveValue(id);
  await click("Overview");
  await click("Activity");
  await expect(page.getByLabel("Filter account")).toHaveValue("");
  const download = page.waitForEvent("download");
  await click("Full statement");
  expect((await download).suggestedFilename()).toBe("ledgerx.csv");
  await click("Sign out");
  await expect(page.getByRole("heading", { name: "Sign in" })).toBeVisible();
});

test("explore a funded demo and inspect upcoming payments", async ({page}, info) => {
  await page.goto("/");
  await page.getByRole("button", {name:/Explore demo/}).click();
  await expect(page.locator(".hero h2")).toHaveText("₹66,337.70", {timeout:15000});
  await expect(page.locator(".account")).toHaveCount(3);
  await expect(page.locator(".bars > div")).toHaveCount(4);
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBeTruthy();
  if (process.env.DEMO_CAPTURE) await page.screenshot({path: "../docs/" + (info.project.name === "mobile" ? "mobile" : "dashboard") + ".png", fullPage:true});
  await page.locator(".upcoming").click();
  await expect(page.getByRole("button", {name:"Cancel", exact:true})).toHaveCount(2);
  await page.getByRole("button", {name:"Beneficiaries"}).click();
  await expect(page.locator(".row")).toHaveCount(4);
  await page.getByRole("button", {name:"Activity"}).click();
  await expect(page.locator(".row")).toHaveCount(16);
});
