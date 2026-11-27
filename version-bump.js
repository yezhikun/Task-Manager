// 版本号自动迭代脚本
// 规则：patch +1（1.0.0 → 1.0.1），同时更新 HTML 中的版本号和构建日期
// 用法：node version-bump.js [major|minor|patch]，默认 patch

const fs = require('fs');
const path = require('path');

const ROOT = __dirname;
const PKG_PATH = path.join(ROOT, 'package.json');
const HTML_PATH = path.join(ROOT, '任务管理系统.html');

// 读取 package.json
const pkg = JSON.parse(fs.readFileSync(PKG_PATH, 'utf-8'));
const oldVersion = pkg.version;

// 解析语义化版本
const [major, minor, patch] = oldVersion.split('.').map(Number);

// 根据参数决定递增哪一段
const level = process.argv[2] || 'patch';
let newVersion;
switch (level) {
    case 'major': newVersion = `${major + 1}.0.0`; break;
    case 'minor': newVersion = `${major}.${minor + 1}.0`; break;
    default:      newVersion = `${major}.${minor}.${patch + 1}`;
}

// 构建日期（Asia/Shanghai 时区 YYYY-MM-DD）
const buildDate = new Date().toLocaleString('en-CA', { timeZone: 'Asia/Shanghai' }).slice(0, 10);

// 更新 package.json
pkg.version = newVersion;
fs.writeFileSync(PKG_PATH, JSON.stringify(pkg, null, 2) + '\n', 'utf-8');

// 更新 HTML 中的版本号和构建日期
let html = fs.readFileSync(HTML_PATH, 'utf-8');

// 精准替换：只换 "版本号" 标签后面紧接的那个 hw-value 里的版本号
// 先定位 "版本号" 所在的 settings-row，再替换同行的 hw-value 内容
html = html.replace(
    /(<div class="hw-label">版本号<\/div>\s*<div class="hw-value">)[^<]*(<\/div>)/,
    `$1v${newVersion}$2`
);

// 精准替换构建日期：只换 "构建日期" 标签后面的 hw-value
html = html.replace(
    /(<div class="hw-label">构建日期<\/div>\s*<div class="hw-value">)[^<]*(<\/div>)/,
    `$1${buildDate}$2`
);

// 同步「关于系统」里的 APP 下载入口（文件名与显示版本）
html = html.replace(
    /(href="\/api\/app\/download" download="TaskManager-v)[^"]*(\.apk"[\s\S]*?<i class="fas fa-download"><\/i>下载 v)[^<]*/,
    `$1${newVersion}$2${newVersion}`
);

fs.writeFileSync(HTML_PATH, html, 'utf-8');

// 同步 Android 清单版本号（aapt2 会以清单中的 versionCode / versionName 为准）
const MANIFEST_PATH = path.join(ROOT, 'android', 'AndroidManifest.xml');
const [nMajor, nMinor, nPatch] = newVersion.split('.').map(Number);
let manifest = fs.readFileSync(MANIFEST_PATH, 'utf-8');
manifest = manifest.replace(/android:versionCode="\d+"/, `android:versionCode="${nMajor * 10000 + nMinor * 100 + nPatch}"`);
manifest = manifest.replace(/android:versionName="[^"]*"/, `android:versionName="${newVersion}"`);
fs.writeFileSync(MANIFEST_PATH, manifest, 'utf-8');

console.log(`[version-bump] ${oldVersion} → ${newVersion} (${level})`);
console.log(`[version-bump] build date → ${buildDate}`);
