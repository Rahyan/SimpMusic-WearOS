// Write in bounded batches to avoid a rope node for every token in a large program.
var __solverAstring = Object.create(lib.lib.astring);
Object.defineProperty(__solverAstring, 'generate', {
  value: function (node, options) {
    var settings = Object.assign({indent: '', lineEnd: '\n'}, options);
    if (node.type !== 'Program' || settings.output) return lib.lib.astring.generate(node, settings);
    var parts = [], chunks = [];
    settings.output = {write: function(text) {
      if (text === '') return;
      parts.push(text);
      if (parts.length === 4096) {
        chunks.push(parts.join(''));
        parts.length = 0;
      }
    }};
    lib.lib.astring.generate(node, settings);
    chunks.push(parts.join(''));
    return chunks.join('');
  }
});
var require = function (name) {
  if (name === 'astring') return __solverAstring;
  if (name === 'meriyah') return lib.lib.meriyah;
  throw new Error('Unsupported solver module');
};
