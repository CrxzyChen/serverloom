const { existsSync, mkdirSync } = require('node:fs')
const { join, dirname, resolve } = require('node:path')
const { productName } = require('../package.json')
const appId = 'dev.serverloom.desktop'

// Keep the pre-rename profile for both single-instance locking and local data.
// An explicit profile takes precedence so portable QA never opens the user's vault.
function configureProfile(app, env = process.env) {
  const testPath = !app.isPackaged && env.SERVERS_TEST_DATA
  const override = app.commandLine.getSwitchValue('user-data-dir')
  const directory = resolve(testPath || override || join(app.getPath('appData'), 'serverloom'))
  mkdirSync(directory, { recursive: true })
  app.setPath('userData', directory)
  app.setPath('sessionData', directory)
}

function installedDesktop(app, platform = process.platform) {
  if (!app.isPackaged || platform !== 'win32') return false
  const directory = dirname(app.getPath('exe'))
  return [productName, 'ServerLoom'].some(name => existsSync(join(directory, 'Uninstall ' + name + '.exe')))
}

// Only retarget an existing, enabled opt-in after an in-place Windows upgrade.
// Skip portable copies, explicit QA profiles and settings disabled in Task Manager.
function migrateLoginItem(app, preferences) {
  if (!app.isPackaged || preferences?.loginStartup !== true || app.commandLine.hasSwitch('user-data-dir')) return
  const path = join(dirname(app.getPath('exe')), 'ServerLoom.exe')
  const args = preferences.startHidden ? ['--hidden'] : []
  const previous = app.getLoginItemSettings({ path, args })
  if (!previous.openAtLogin || !previous.launchItems?.some(item =>
    item.name === appId && item.scope === 'user' && item.enabled &&
    item.path.toLowerCase() === path.toLowerCase() &&
    item.args.length === args.length && item.args.every((arg, i) => arg === args[i])
  )) return
  app.setLoginItemSettings({ name: appId, openAtLogin: true, args })
}

module.exports = { appId, configureProfile, installedDesktop, migrateLoginItem }
