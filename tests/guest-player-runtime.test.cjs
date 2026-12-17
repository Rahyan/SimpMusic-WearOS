// Run with node --test tests/guest-player-runtime.test.cjs. No network or Android SDK required.
const assert = require('node:assert/strict');
const { createHash } = require('node:crypto');
const { readFileSync } = require('node:fs');
const { join } = require('node:path');
const { test } = require('node:test');
const vm = require('node:vm');

const src = join(__dirname, '../service/kotlinYtmusicScraper/src');
const main = join(src, 'main/assets/standalone-player');
const reference = join(src, 'androidTest/assets/standalone-baseline');
const asset = (dir, file) => readFileSync(join(dir, file), 'utf8').replace(/\r\n/g, '\n');
const digest = text => createHash('sha256').update(text).digest('hex');

function load(dir) {
    const ctx = vm.createContext({}, {codeGeneration: {strings: false, wasm: false}});
    for (const file of ['solver-polyfill.js', 'solver-lib.js']) vm.runInContext(asset(main, file), ctx);
    vm.runInContext(asset(dir, 'solver-host.js'), ctx);
    const core = asset(dir, 'solver-core.js');
    // Expose only the parser/formatter for the test. Never execute the generated program.
    const hook = 'return j(Y);';
    assert.equal(core.split(hook).length, 2);
    const exports = dir === main ? '{prepare:prepareSource,visitChildren,sourcePlan,callTree,streamingParser}' : '{prepare:F}';
    vm.runInContext(core.replace(hook, 'return ' + exports + ';'), ctx);
    return ctx;
}

const original = load(reference);
const shipping = load(main);
const example = [
    'function outer(value) {',
    '  let n, sum = 0; const obj = { value, other: -1 };',
    '  if (value) obj.value += this.x; else return;',
    '  for (let i=0; i<4; i++) { sum += i; }',
    '  try { return value && value?.field ? obj : new Map([[value, n]]); }',
    '  catch (e) { throw e; }',
    '}',
    'const arrow = (a, ...rest) => [a,, ...rest];',
    'const f = function named(x) { if (x) return (x, x+1); };',
    'class C { get x() { return /abc/i; } }',
    'switch (n) { case 2: break; default: f(...arr); }',
].join('\n');

test('the benchmark reference and ESTree parser still match the pinned assets', () => {
    assert.equal(digest(asset(reference, 'solver-core.js')), '0d53402acfb7633a0cef0f7721a4c6afcaf535e69b9929b3735cd91d86b4d304');
    const pinned = asset(main, 'solver-lib.js').replace(/\/\* SM-BEGIN \*\/[\s\S]+?\/\* SM-END \*\//, 'c.push(En(n,i,t,e,{},4));');
    assert.equal(digest(pinned), 'e6fe4b2737342acc9d89fa5f92d396327f70e4eb440502559dd10698db4eeb92');
});

test('direct traversal preserves child identities, order, optional fields and sparse arrays', () => {
    const parse = shipping.lib.lib.meriyah.parse;
    const child = value => value && typeof value === 'object' && 'type' in value;
    const seen = new Set();
    function verify(node) {
        seen.add(node.type);
        const expected = Object.values(node).flat().filter(child);
        const actual = [];
        shipping.jsc.visitChildren(node, value => actual.push(value));
        assert.equal(actual.length, expected.length, node.type);
        for (let i = 0; i < expected.length; i++) {
            assert.equal(actual[i], expected[i], node.type + ' at child ' + i);
            verify(expected[i]);
        }
    }
    verify(parse(example));
    verify({type: 'UnknownNode', first: null, items: [null, parse('x')], last: parse('y')});
    assert.ok(seen.size >= 30);
});

test('batched generation is byte-identical across many buffer boundaries', () => {
    const generate = ctx => vm.runInContext('require("astring").generate', ctx);
    const tree = shipping.lib.lib.meriyah.parse(example + '\n' +
        'obj.name = ["a", null, /test/, 1n, true, "\\u00e9",, 42];\n'.repeat(3000));
    assert.equal(generate(shipping)(tree), generate(original)(tree));
});

test('both supported wrapper layouts prepare identical source', () => {
    for (const script of [
        '(function(){' + example + '}).call(this);',
        'var box = {};(function(g){var window = this;' + example + '})(box);',
    ]) {
        assert.equal(shipping.jsc.prepare(script), original.jsc.prepare(script));
    }
});

test('the local browser can start before page data arrives', () => {
    const ctx = vm.createContext({
        __clock: () => 0,
        __atob: text => Buffer.from(text, 'base64').toString('latin1'),
        __btoa: text => Buffer.from(text, 'latin1').toString('base64'),
        __random: length => Buffer.alloc(length).toString('latin1'),
    });
    for (const file of ['page-data.js', 'environment.js', 'jsdom.js', 'browser.js']) {
        vm.runInContext(asset(main, file), ctx, {timeout: 10000});
    }
    assert.equal(vm.runInContext('document === window.document && document.body instanceof HTMLElement', ctx), true);
    assert.equal(vm.runInContext('typeof yt', ctx), 'undefined');
    ctx.page = '{"settings":{"theme":"dark"}}';
    vm.runInContext('var yt = {config_:JSON.parse(page)}; window.yt = yt;', ctx);
    assert.equal(ctx.window.yt.config_.settings.theme, 'dark');
    assert.equal(ctx.parsePublicPageData('{"loaded":true}').loaded, true);
});

function wrapped(body, withMatch = true) {
    const match = withMatch ? 'g.sample=function(){obj.method("alr","yes");};' : '';
    return 'var _yt_player={};(function(g){var window=this;' + match + body + '})(_yt_player);';
}

// The compact path keeps the original spelling of unchanged code. Parse and
// reprint both programs with identical settings. Do not execute either one.
function canonical(text) {
    return shipping.require('astring').generate(shipping.lib.lib.meriyah.parse(text));
}
function comparePrepared(program) {
    const fast = shipping.jsc.prepare(program);
    const reference = original.jsc.prepare(program);
    assert.equal(canonical(fast), canonical(reference));
    return fast;
}

test('only a complete supported wrapper may take the compact path', () => {
    assert.equal(shipping.jsc.sourcePlan('(function(){}).call(this);'), null);
    assert.equal(shipping.jsc.sourcePlan(wrapped('').replace('window=this', 'x=this')), null);
    assert.equal(shipping.jsc.sourcePlan(wrapped('') + 'something();'), null);
    assert.equal(shipping.jsc.sourcePlan(wrapped('').replace('})(_', '}.call(_')), null);
    const sample = 'g.add=function(x){return x+1;};';
    const source = wrapped(sample);
    const start = source.indexOf(sample);
    const plan = shipping.jsc.sourcePlan(source);
    assert.equal(plan.read(start), start + sample.length);
    assert.ok(comparePrepared(source).includes(sample));
});

test('public preparation is available without running any of the program', () => {
    // Load the shipping exports here. The parser inspection helper substitutes
    // its own exports and would hide a missing worker entry point.
    const ctx = vm.createContext({touched: false}, {codeGeneration: {strings: false, wasm: false}});
    for (const file of ['solver-polyfill.js', 'solver-lib.js', 'solver-host.js', 'solver-core.js']) {
        vm.runInContext(asset(main, file), ctx);
    }
    const program = wrapped('g.sample=function(x){return x;};touched=true;');
    const prepared = ctx.jsc.prepare(program);
    const parser = ctx.jsc.streamingParser();
    assert.ok(parser.scan(program.slice(0, -10)) > 0);
    assert.equal(parser.finish(program), prepared);
    assert.equal(ctx.touched, false);
    assert.equal(prepared, comparePrepared(program));
    assert.ok(prepared.includes('touched=true'));
});

test('every split including escapes, comments, unicode and regex literals matches full preparation', () => {
    const source = wrapped([
        'g.abc=function(x){return x+1;};',
        'var foo,bar;',
        'var text="quotes\\";and}\\n";',
        'g.data=function(n){return /[;\\}]/.test(n);};',
        '/* ; } */ g.何=function(n){return "🎵";};',
        'var n=3\nn+=4;',
        'g.sample2=function(){obj.method("alr","yes");};',
        'g.alias=g.abc;g.invoke(1);',
    ].join('\n'));
    const expected = comparePrepared(source);
    let largest = 0;
    for (let i=0; i<source.length; i++) {
        const reader = shipping.jsc.streamingParser();
        const saved = reader.scan(source.slice(0, i));
        largest = Math.max(largest, saved);
        assert.ok(saved <= i);
        assert.equal(reader.finish(source), expected, 'split at '+i);
    }
    assert.ok(largest > source.length * .75);
    const reader = shipping.jsc.streamingParser();
    for (let i=0; i<source.length; i+=23) reader.scan(source.slice(0, i));
    assert.equal(reader.finish(source), expected);
});

test('a changed prefix, wrapper or missing candidate never reuses previous nodes', () => {
    const reader = shipping.jsc.streamingParser();
    const first = wrapped('old=1;old=2;old=3;old=4;');
    assert.ok(reader.scan(first.slice(0,-10)) > first.indexOf('old'));
    for (const changed of [
        first.replace('old=1', 'newVar=5'), wrapped('g.empty=function(){};', false),
        '(function(){let item = 7;}).call(this);',
    ]) assert.equal(reader.finish(changed), shipping.jsc.prepare(changed));
    assert.throws(() => reader.finish(first.slice(0,-3)));
});

test('an unrecognised function layout falls back to the complete reference parser', () => {
    const input = wrapped('g.add=function(x){return x+1;};', false);
    assert.equal(shipping.jsc.prepare(input), original.jsc.prepare(input));
    const readsMember = 'g.fn=function(){return obj.prototype.key;};';
    const program = wrapped(readsMember);
    const start = program.indexOf(readsMember);
    assert.equal(shipping.jsc.sourcePlan(program).read(start), start + readsMember.length);
    comparePrepared(program);
});

test('a constant bracket key keeps the matching installer call and no other call', () => {
    for (const [name, other] of [['g.table[1]', 'g.table[2]'], ['g.table["a"]', 'g.table["b"]'],
        ['g.table[g.names[1]]', 'g.table[g.names[2]]']]) {
        const program = wrapped(name + '=function(){obj.prototype={};};' + other + '();' + name + '();');
        const prepared = shipping.jsc.prepare(program);
        assert.ok(prepared.includes(name + '();'));
        assert.ok(!prepared.includes(other + '();'));
        canonical(prepared);
    }
});

test('automatic semicolons, escaped names and a later match retain the reference ordering', () => {
    for (const body of [
        'fn=function(){return 3;};\ng.x=5\nvar y=g.x\ng.y=y',
        'g.first=function(){\nreturn 1;\n};\nx=2\n/* gap */\ng.second=function(){return 2;};',
        'g.first=function(x){return x;};g.second=function(x){obj.method("\\u0061lr","yes");};',
        'g.a=function(){g.\\u0070rototype=2;};g.a();',
        'g.a=function(){return new A(3,true);};g.b=function(){return new B(2,false);};',
    ]) comparePrepared(wrapped(body));
});

test('ambiguous syntax and observable assignments use the full parser', () => {
    const samples = [
        'a=function(s){return /[}]/.test(s);};',
        'a=function(s){/* } */return s/2;};',
        'a=function(){return "x\\x22}";};',
        'a=function(s){return ' + '\x60' + 'item: $' + '{s}' + '\x60' + ';};',
        'a=function(){b.prototype={};};',
        'a=function(){b.prototype+=1;};',
        'a=function(){return new Box(value, (! ( 0 )));};',
        'a=function(){return new Box(value, (true));};',
        'a=function(){target.method("alr", "yes");};',
        'a=function(){target.method("\\u0061lr", "yes");};',
        'a=function(){return 1;}',
        'a=function(){return 1;}();',
        'a=async function(){return 5;};',
        'a=function*(x){yield x;};',
    ];
    for (const statement of samples) {
        const text = wrapped(statement + '\n');
        assert.equal(shipping.jsc.sourcePlan(text).read(text.indexOf(statement)), 0, statement);
        comparePrepared(text);
    }
});

test('only unambiguous division and unrelated constructor arguments can be deferred', () => {
    const safe = [
        'return (a/2);',
        'return x[1]/(y+1);',
        'return 1/2;',
        'x=a/b;',
        'return new Box(x, false, true);',
        'return new lib.Box({value:f(a,true)}, "text", !0);',
        'return new Box(",", f(x, !0));',
        'return new Box([a,true], x) + new Other(y, false);',
    ];
    const parse = [
        'return /[}]/.test(x);',
        'return a/* } */ /2;',
        'return a// }\n /2;',
        'if(a)/[}]/.test(x);',
        'return new Box(f(a,b), (! (0)));',
        'return new Box({a:[1,2]}, (true));',
        'return new Box("x),", true);',
        'return new Box(x, new Other(1,true));',
        'return new Box(a,b) + new Ctor(c,!0);',
        'return new (factory())(a,true);',
        'return new lib[key](x, true);',
    ];
    for (const body of [...safe, ...parse]) {
        const statement = 'g.value=function(a,b){' + body + '};';
        const program = wrapped(statement);
        const start = program.indexOf(statement);
        assert.equal(shipping.jsc.sourcePlan(program).read(start),
            safe.includes(body) ? start + statement.length : 0, body);
        comparePrepared(program);
    }
});

test('only complete lists of identifiers and flat numeric tables skip declaration parsing', () => {
    const simple = [
        'var a,b,c;',
        'var a_2,\n$x,abc;',
        'var priority={a:2,\n_b:800,$x:1};',
    ];
    const complex = [
        'var value=make();',
        'var a,b=make(),c;',
        'var map={a:2,b:new Box(x,true)};',
        'var nested={a:{b:3}};',
        'var a,b,c\n',
        'var map={a:2},more=1;',
        'var x=[0,1,2];',
    ];
    for (const statement of [...simple, ...complex]) {
        const text = wrapped(statement);
        const start = text.indexOf(statement);
        assert.equal(shipping.jsc.sourcePlan(text).read(start),
            simple.includes(statement) ? start + statement.length : 0, statement);
        comparePrepared(text);
    }
});

test('plain member copies keep their boundaries and leave lookup tables to the parser', () => {
    const statement = 'g.items[3].x=g.current.value;';
    const text = wrapped(statement + 'g.mark=1;');
    const plan = shipping.jsc.sourcePlan(text);
    assert.equal(plan.read(text.indexOf(statement)), text.indexOf('g.mark'));
    comparePrepared(text);
    for (const source of [
        'g.x=g.current\nnext();',
        'g.x=(g.a,g.b);',
        'g.x="set,alr,yes".split(",");',
        'g.x=[1,2,3];',
        'g.x=obj.call(4,9);',
    ]) {
        const program = wrapped(source);
        assert.equal(shipping.jsc.sourcePlan(program).read(program.indexOf(source)), 0, source);
        comparePrepared(program);
    }
});

test('late initializers keep numeric calls and never hide earlier table candidates', () => {
    const functions = Array.from({length:30}, (_, i) => 'g.f' + i + '=function(){};');
    const initializer = 'var key=box.find((12), 8),extra="a;b";';
    const program = wrapped(functions.join('') + initializer + 'after();');
    const plan = shipping.jsc.sourcePlan(program);
    const start = program.indexOf(initializer);
    for (const fn of functions) {
        assert.equal(plan.read(start), 0);
        assert.equal(plan.read(program.indexOf(fn)), program.indexOf(fn) + fn.length);
    }
    assert.equal(plan.read(start), program.indexOf('after()'));
    const call = shipping.jsc.callTree({type:'EmptyStatement',deferred:initializer}, 'find');
    assert.equal(call.declarations[0].init.arguments[0].value, 12);
    comparePrepared(program);
    for (const stmt of [
        'var a=1\nunrelated();',
        'var a=2\u2028unrelated();',
        'var a=3/*\n*/unrelated();',
        'var a=function(){obj.method("alr","yes");};',
        'var a=()=>4;',
        'var a={f(){return 5;}};',
        'var a="escaped\\";end";',
    ]) {
        const text = wrapped(functions.join('') + stmt);
        const guard = shipping.jsc.sourcePlan(text);
        for (const fn of functions) guard.read(text.indexOf(fn));
        assert.equal(guard.read(text.indexOf(stmt)), 0, stmt);
        comparePrepared(text);
    }
});

test('computed calls in a constructor candidate survive parentheses and comments', () => {
    for (const call of ['a[0](1,2)', '(a[0])(1,2)', 'a[0]/* call */(1,2)', 'a[0] ?. (1,2)']) {
        const sample = 'var table="set,alr,yes".split(",");g.run=function(){new Box(x,true);' + call + ';};';
        assert.ok(comparePrepared(wrapped(sample)).includes('g.run'), call);
    }
    const escaped = shipping.lib.lib.meriyah.parse('obj.\\u0072un(3);').body[0];
    escaped.statementText = 'obj.\\u0072un(3);';
    assert.equal(shipping.jsc.callTree(escaped, 'run'), escaped);
});

test('slashes and quoted braces in deferred functions cannot swallow the next statement', () => {
    const keep = [
        'return a.total/b+a.count/b;',
        'var re=/[}/]/g;return re.test(a);',
        'var answer=/a/.test(a) ? 1 : 0;',
        'return (/a\\/b[}]/.test(a));',
        'var text="he said \\"}\\"";return text;',
        "var x='it\\'s }';return x;",
    ];
    const parse = [
        'if(a)/[}]/.test(a);',
        'return a/b/* } */;',
        'return a.b// } \n;',
        'var re=/\\}/;return new Box(a,true);',
        'var text="\\u0079es";return text;',
        'var text="end\\\n}";',
    ];
    for (const body of [...keep, ...parse]) {
        const statement = 'g.val=function(a,b){' + body + '};';
        const program = wrapped(statement + 'discard();g.second=function(){obj.method("alr","yes");};');
        const plan = shipping.jsc.sourcePlan(program);
        const start = program.indexOf(statement);
        assert.equal(plan.read(start), keep.includes(body) ? start + statement.length : 0, body);
        assert.ok(!comparePrepared(program).includes('discard()'));
    }
});

test('a division at the end of a line cannot start a regexp or swallow the next statement', () => {
    const divided = 'g.divide=function(x){return Math.floor(x)/2\n};';
    const pattern = 'g.regex=function(x){if (x) /[}]/.test(x);\n};';
    const program = wrapped(divided + pattern);
    const plan = shipping.jsc.sourcePlan(program);
    assert.equal(plan.read(program.indexOf(divided)), program.indexOf(pattern));
    assert.equal(plan.read(program.indexOf(pattern)), 0);
    comparePrepared(program);
});

test('a deferred assignment is still searched when another node references it', () => {
    const source = 'x=function(){return obj.run((42), 7);};';
    const item = {type:'EmptyStatement', deferred:source};
    assert.equal(shipping.jsc.callTree(item, 'elsewhere'), item);
    const tree = shipping.jsc.callTree(item, 'run');
    assert.equal(tree.expression.right.body.body[0].argument.arguments[0].value, 42);
    assert.equal(shipping.jsc.callTree(tree, 'run'), tree);
});

test('retained statements, dropped calls and nested bodies preserve the original program', () => {
    let body = '"use strict";';
    for (let i = 0; i < 300; i++) {
        body += [
            'g.fn' + i + '=function(a,b){var obj={text:"};",other:\'{\'};if(a){return function(){return obj;};}return b;};',
            'g.fn' + i + '(9,7);',
            'g.obj[' + i + ']=function(x){return x + "®";};',
            'g.fn' + i + '.sub=function(r){return r/2;};',
            'g.arr[g.idx[1]]=function(){return 1;};',
            'g.fn' + i + '.other=function(){\nreturn (3 + 4)\n};',
        ].join('\n');
    }
    const result = comparePrepared(wrapped(body));
    assert.ok(!result.includes('g.fn0(9,7)'));
    assert.ok(result.includes('g.fn299='));
    comparePrepared(wrapped('g.fn=function(){return "✨";};' + example));
});
