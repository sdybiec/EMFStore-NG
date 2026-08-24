/**
 * electron-builder `afterSign` hook: submit the signed macOS app to Apple for notarization (ADR 0015 phase 5).
 *
 * Runs only for the macOS build, and only when the notarization credentials are present in the environment — so the
 * same `electron-builder` invocation produces an *unsigned, un-notarized* app locally / in an unsigned CI dry-run, and
 * a fully notarized app on a runner that has the secrets. Credentials (never hard-coded — supplied as CI secrets):
 *   APPLE_ID                     the Apple Developer account email
 *   APPLE_APP_SPECIFIC_PASSWORD  an app-specific password for that account (not the account password)
 *   APPLE_TEAM_ID                the Developer Team ID the signing identity belongs to
 *
 * `@electron/notarize` is already on disk as a transitive dependency of electron-builder.
 */
const { notarize } = require("@electron/notarize");

exports.default = async function notarizing(context) {
  const { electronPlatformName, appOutDir } = context;
  if (electronPlatformName !== "darwin") {
    return; // only macOS apps are notarized
  }

  const { APPLE_ID, APPLE_APP_SPECIFIC_PASSWORD, APPLE_TEAM_ID } = process.env;
  if (!APPLE_ID || !APPLE_APP_SPECIFIC_PASSWORD || !APPLE_TEAM_ID) {
    console.log(
      "notarize: skipped — set APPLE_ID, APPLE_APP_SPECIFIC_PASSWORD, and APPLE_TEAM_ID to notarize (unsigned/dry-run build).",
    );
    return;
  }

  const appName = context.packager.appInfo.productFilename;
  const appPath = `${appOutDir}/${appName}.app`;
  console.log(`notarize: submitting ${appName}.app to Apple (this can take several minutes)…`);
  await notarize({
    appBundleId: context.packager.appInfo.id,
    appPath,
    appleId: APPLE_ID,
    appleIdPassword: APPLE_APP_SPECIFIC_PASSWORD,
    teamId: APPLE_TEAM_ID,
  });
  console.log(`notarize: ${appName}.app notarized and stapled.`);
};
