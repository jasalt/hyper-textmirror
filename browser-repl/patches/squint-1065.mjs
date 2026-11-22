// TEMPORARY patch for squint-cljs 0.16.213, applied by `postinstall`.
//
// Bug: `js-delete` in return position compiles to `return return delete …`
// (invalid JS). https://github.com/squint-cljs/squint/issues/1065
// Fixed upstream in PR #1066 (main 0be754b) but not yet released.
//
// REMOVE when upgrading squint-cljs to a release that includes #1066:
// delete this file and the `postinstall` script in package.json.
// The script fails if the installed version isn't 0.16.213, so it can't be
// forgotten after an upgrade.
import {readFileSync, writeFileSync} from 'node:fs';

const pkg = 'node_modules/squint-cljs';
const {version} = JSON.parse(readFileSync(`${pkg}/package.json`, 'utf8'));
if (version !== '0.16.213') {
  console.error(`patches/squint-1065.mjs targets squint-cljs 0.16.213, found ${version}.
If ${version} includes squint PR #1066, delete this patch and the postinstall script.`);
  process.exit(1);
}

// Drop the extra emit-return (minified `Nq`) around the js-delete emitter.
const file = `${pkg}/lib/compiler.js`;
const tail = '"delete ~{}[~{}]",new $APP.C(null,a,new $APP.C(null,c,null,1,null),2,null),3,null),4,null),b)';
const fixed = `return Iq.h(new $APP.C(null,rj,new $APP.C(null,${tail}`;
const buggy = `return Nq(Iq.h(new $APP.C(null,rj,new $APP.C(null,${tail},b)`;

const src = readFileSync(file, 'utf8');
if (src.includes(fixed)) process.exit(0); // already patched
if (!src.includes(buggy)) {
  console.error(`patches/squint-1065.mjs: expected code not found in ${file}`);
  process.exit(1);
}
writeFileSync(file, src.replace(buggy, fixed));
console.log('patched squint-cljs for squint#1065');
