# Customer browser verification

Test source: `frontend/customer-deep.spec.ts`. Run against isolated local compose:

```sh
cd frontend
BASE_URL=http://127.0.0.1:18080 CHANNEL=chrome npx playwright test customer-deep.spec.ts --workers=2 --reporter=line
```

Uses newly registered synthetic accounts only, installed Chrome, desktop and 375×812 mobile. No shared roles or database edits.

Coverage: registration/login/logout; empty states; first/additional accounts; all four payment kinds; deposits, withdrawals, own transfer, external beneficiary; native amount limits; overdraft/self transfer/unknown destination rejection; duplicate beneficiary rejection; details, reverse/refund, dialog Close/Escape; notification empty/populated/error; all three schedule frequencies/create/cancel/dismiss; account filter and View all; CSV filename/header/8 signed ledger rows and account totals; page and refresh persistence; load failure/retry; statement failure; access-token refresh success and failed refresh; payment retry idempotency key reuse; responsive overflow.

Confirmed defects reported to primary agent:

1. Refunding an own-account transfer restores balances but destination-account Activity omits the refund. Reproduce: open Alpha/Beta, deposit Alpha, transfer Alpha→Beta, Details→Refund, select Beta account. Expected both transfer and refund; initially only transfer appeared, on desktop/mobile. Primary patched original destination inheritance in history.
2. Compensation movement sign missing/incorrect in original implementation. Primary patched original payment kind and direction handling. Dedicated assertions cover external reverse +₹20.20, withdrawal reverse +₹10, deposit refund −₹5.
3. Registering leaves registration mode active after logout/session expiry. Reproduce: register; invalidate access+refresh response; click Refresh. Authentication screen says Create your profile/Register while alert requests signing in. Primary patched registration-mode reset.

Final primary-agent rerun passed all eight customer scenarios across desktop and mobile, as part of 16 passing browser tests (47.2 seconds). A further mobile-only authentication-error visibility defect was traced to the broad .auth p CSS rule and fixed before this run. Earlier failures above captured before fixes; a temporary Reverse assertion also matched the original row's Reversed status and has been corrected to exact kind heading.
