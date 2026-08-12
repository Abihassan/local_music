import { execSync } from "node:child_process";
import fs from "node:fs";
import path from "node:path";

const root = process.cwd();
const checks = [];
function command(cmd) {
  try { return execSync(cmd, {stdio:["ignore","pipe","ignore"], encoding:"utf8"}).trim(); }
  catch { return null; }
}
function add(name, ok, detail) {
  checks.push({name, ok, detail});
  console.log(`${ok ? "PASS" : "FAIL"}  ${name}${detail ? ` — ${detail}` : ""}`);
}

const node = command("node --version");
add("Node.js", !!node, node ?? "Node.js not found");

const java = command(process.platform === "win32" ? "java -version 2>&1" : "java -version 2>&1");
const javaMajor = java?.match(/version\s+"?(\d+)/)?.[1];
add("JDK 17+", !!javaMajor && Number(javaMajor) >= 17, javaMajor ? `Java ${javaMajor}` : "JDK not found");

const adb = command(process.platform === "win32" ? "adb version" : "adb version");
add("ADB", !!adb, adb ? adb.split("\n")[0] : "ADB not found");

const sdk = process.env.ANDROID_HOME || process.env.ANDROID_SDK_ROOT;
add("Android SDK environment", !!sdk, sdk ?? "ANDROID_HOME/ANDROID_SDK_ROOT not set");

const wrapper = path.join(root, "android", "gradle", "wrapper", "gradle-wrapper.jar");
add("Gradle wrapper JAR", fs.existsSync(wrapper), fs.existsSync(wrapper) ? "present" : "missing — run `gradle wrapper` from android/ once Gradle is installed");

const nodeModules = fs.existsSync(path.join(root, "node_modules"));
add("npm dependencies", nodeModules, nodeModules ? "node_modules present" : "run `npm install`");

const failed = checks.filter(x => !x.ok);
console.log(`\n${checks.length - failed.length}/${checks.length} checks passed.`);
process.exitCode = failed.length ? 1 : 0;
