// Keep the upstream solver intact. Astring's formatting options reduce the public
// source retained in the VM and cache without changing the generated statements.
var __solverAstring = Object.create(lib.lib.astring);
Object.defineProperty(__solverAstring, 'generate', {
  value: function (node, options) {
    return lib.lib.astring.generate(node, Object.assign({indent: '', lineEnd: '\n'}, options));
  }
});
var require = function (name) {
  if (name === 'astring') return __solverAstring;
  if (name === 'meriyah') return lib.lib.meriyah;
  throw new Error('Unsupported solver module');
};
