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
  await click("Register");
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
  await click("Transfer");
  await fill("Destination account ID", id);
  await fill("Amount", "20");
  await click("Confirm");
  await expect(savings).toContainText("₹20.00");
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
  await click("Activity");
  const download = page.waitForEvent("download");
  await click("Full statement");
  expect((await download).suggestedFilename()).toBe("ledgerx.csv");
  await click("Sign out");
  await expect(page.getByRole("heading", { name: "Sign in" })).toBeVisible();
});
