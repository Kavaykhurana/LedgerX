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
  await fill("Amount", "100");
  await expect(page.getByRole("alert")).toHaveCount(0);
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
  const account = page.getByLabel("Filter account");
  await expect(account).toHaveValue(id);
  const original = page.locator(".row").filter({ hasText: "Transfer · Everyday → Savings" });
  const refund = page.locator(".row").filter({ hasText: "Refund · Savings → Everyday" });
  await expect(original).toContainText("+₹20.00");
  await expect(refund).toContainText("−₹20.00");
  await account.selectOption({ label: "Everyday" });
  await expect(original).toContainText("−₹20.00");
  await expect(refund).toContainText("+₹20.00");
  await page.getByRole("combobox", { name: "Status", exact: true }).selectOption("REFUNDED");
  await expect(page.locator(".row")).toHaveCount(1);
  await original.getByRole("button").click();
  await expect(page.getByRole("dialog")).toContainText("Refunded");
  await expect(page.getByRole("button", { name: "Refund", exact:true })).toHaveCount(0);
  await page.keyboard.press("Escape");
  await expect(original.getByRole("button")).toBeFocused();
  await click("Clear filters");
  await expect(original.locator("strong").last()).toHaveText("₹20.00");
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
  const rows = page.locator(".row");
  await expect(rows).toHaveCount(16);
  const search = page.getByLabel("Search payments");
  await search.fill("ORCHARD");
  await expect(rows).toHaveCount(3);
  await page.getByRole("combobox", { name: "Type", exact: true }).selectOption("TRANSFER");
  await expect(page.getByText("No payments match these filters.")).toBeVisible();
  await page.getByRole("button", { name: "Clear filters" }).click();
  await expect(rows).toHaveCount(16);
  await search.fill("643.80");
  await expect(rows).toHaveCount(1);
  await rows.getByRole("button", {name:"Details"}).click();
  const receipt = page.locator(".receipt");
  await expect(receipt).toContainText("Fresh produce");
  await expect(receipt).toContainText("₹643.80");
  const paymentId = await receipt.locator("dd").last().innerText();
  await page.evaluate(() => { window.print = () => document.title = "Print requested"; });
  await page.getByRole("button", {name:"Print / Save PDF"}).click();
  await expect(page).toHaveTitle("Print requested");
  await page.emulateMedia({ media: "print" });
  await expect(page.locator("main")).toBeHidden();
  await expect(receipt).toBeVisible();
  await page.emulateMedia({ media: "screen" });
  await page.getByRole("button", {name:"Close"}).click();
  await search.fill(paymentId);
  await expect(rows).toHaveCount(1);
  await expect(rows).toContainText("Fresh produce");
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBeTruthy();
});
