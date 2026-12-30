/**
 * @fileoverview Minimal Manifest V3 Chrome and Web API externs for the
 * declarative-tab-groups ClojureScript service worker and command console.
 *
 * Declares strictly the 15 non-focusing TabStrip operations on `tabs`,
 * `tabGroups`, `windows`, `scripting`, and `extension` (excluding focusing or
 * activating calls such as `windows.update` and `tabs.highlight`), plus the
 * required MV3 runtime, alarms, storage, and action hooks.
 *
 * @externs
 */

/** @const */
var chrome = {};

/** @const */
chrome.tabs = {};

/**
 * @param {number} tabId
 * @return {!Promise<!Object>}
 */
chrome.tabs.get = function(tabId) {};

/**
 * @param {!Object} createProperties
 * @return {!Promise<!Object>}
 */
chrome.tabs.create = function(createProperties) {};

/**
 * @param {number} tabId
 * @param {!Object} updateProperties
 * @return {!Promise<(!Object|undefined)>}
 */
chrome.tabs.update = function(tabId, updateProperties) {};

/**
 * @param {(number|!Array<number>)} tabIds
 * @param {!Object} moveProperties
 * @return {!Promise<*>}
 */
chrome.tabs.move = function(tabIds, moveProperties) {};

/**
 * @param {!Object} options
 * @return {!Promise<number>}
 */
chrome.tabs.group = function(options) {};

/**
 * @param {(number|!Array<number>)} tabIds
 * @return {!Promise<void>}
 */
chrome.tabs.ungroup = function(tabIds) {};

/**
 * @param {number=} tabId
 * @return {!Promise<(!Object|undefined)>}
 */
chrome.tabs.discard = function(tabId) {};

/**
 * @param {(number|!Array<number>)} tabIds
 * @return {!Promise<void>}
 */
chrome.tabs.remove = function(tabIds) {};

/** @const */
chrome.tabGroups = {};

/**
 * @param {!Object} queryInfo
 * @return {!Promise<!Array<!Object>>}
 */
chrome.tabGroups.query = function(queryInfo) {};

/**
 * @param {number} groupId
 * @param {!Object} updateProperties
 * @return {!Promise<!Object>}
 */
chrome.tabGroups.update = function(groupId, updateProperties) {};

/** @const */
chrome.windows = {};

/**
 * @param {!Object=} queryOptions
 * @return {!Promise<!Array<!Object>>}
 */
chrome.windows.getAll = function(queryOptions) {};

/**
 * @param {!Object=} queryOptions
 * @return {!Promise<!Object>}
 */
chrome.windows.getLastFocused = function(queryOptions) {};

/**
 * @param {!Object=} createData
 * @return {!Promise<(!Object|undefined)>}
 */
chrome.windows.create = function(createData) {};

/** @const */
chrome.scripting = {};

/**
 * @param {!Object} injection
 * @return {!Promise<!Array<!Object>>}
 */
chrome.scripting.executeScript = function(injection) {};

/** @const */
chrome.extension = {};

/**
 * @return {!Promise<boolean>}
 */
chrome.extension.isAllowedFileSchemeAccess = function() {};

/**
 * @interface
 */
function ChromeEventTarget() {}

/** @param {!Function} callback */
ChromeEventTarget.prototype.addListener = function(callback) {};

/** @param {!Function} callback */
ChromeEventTarget.prototype.removeListener = function(callback) {};

/**
 * @interface
 */
function ChromePort() {}

/** @param {*} message */
ChromePort.prototype.postMessage = function(message) {};

/** @return {void} */
ChromePort.prototype.disconnect = function() {};

/** @type {!ChromeEventTarget} */
ChromePort.prototype.onMessage;

/** @type {!ChromeEventTarget} */
ChromePort.prototype.onDisconnect;

/** @const */
chrome.runtime = {};

/** @type {string} */
chrome.runtime.id;

/** @type {(?{message: (string|undefined)}|undefined)} */
chrome.runtime.lastError;

/**
 * @param {string} application
 * @return {!ChromePort}
 */
chrome.runtime.connectNative = function(application) {};

/**
 * @return {{version: string}}
 */
chrome.runtime.getManifest = function() {};

/**
 * @param {string} path
 * @return {string}
 */
chrome.runtime.getURL = function(path) {};

/**
 * @param {*} message
 * @param {function(*): void=} responseCallback
 * @return {*}
 */
chrome.runtime.sendMessage = function(message, responseCallback) {};

/** @type {!ChromeEventTarget} */
chrome.runtime.onMessage;

/** @type {!ChromeEventTarget} */
chrome.runtime.onStartup;

/** @type {!ChromeEventTarget} */
chrome.runtime.onInstalled;

/** @const */
chrome.alarms = {};

/**
 * @param {string} name
 * @param {!Object} alarmInfo
 * @return {!Promise<void>}
 */
chrome.alarms.create = function(name, alarmInfo) {};

/**
 * @param {string=} name
 * @return {!Promise<boolean>}
 */
chrome.alarms.clear = function(name) {};

/** @type {!ChromeEventTarget} */
chrome.alarms.onAlarm;

/** @const */
chrome.storage = {};

/** @const */
chrome.storage.local = {};

/**
 * @param {(string|!Array<string>|!Object|null)=} keys
 * @return {!Promise<!Object>}
 */
chrome.storage.local.get = function(keys) {};

/**
 * @param {!Object} items
 * @return {!Promise<void>}
 */
chrome.storage.local.set = function(items) {};

/** @type {!ChromeEventTarget} */
chrome.storage.onChanged;

/** @const */
chrome.action = {};

/** @type {!ChromeEventTarget} */
chrome.action.onClicked;

/**
 * @interface
 */
function NavigatorUserAgentBrand() {}

/** @type {string} */
NavigatorUserAgentBrand.prototype.brand;

/** @type {string} */
NavigatorUserAgentBrand.prototype.version;

/**
 * @interface
 */
function NavigatorUserAgentData() {}

/** @type {!Array<!NavigatorUserAgentBrand>} */
NavigatorUserAgentData.prototype.brands;

/**
 * @param {!Array<string>} hints
 * @return {!Promise<{fullVersionList: (!Array<!NavigatorUserAgentBrand>|undefined)}>}
 */
NavigatorUserAgentData.prototype.getHighEntropyValues = function(hints) {};

/** @type {(!NavigatorUserAgentData|undefined)} */
Navigator.prototype.userAgentData;

/**
 * @param {string} url
 * @param {(string|!URL)=} base
 * @return {?URL}
 */
URL.parse = function(url, base) {};

/** @return {void} */
AbortSignal.prototype.throwIfAborted = function() {};
