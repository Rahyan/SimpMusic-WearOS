// The bundled Android V8 predates structuredClone. The solver clones ESTree data;
// preserve cycles, bigint and RegExp literals rather than serializing through JSON.
if (!Object.hasOwn) Object.hasOwn=function(object,key){return Object.prototype.hasOwnProperty.call(object,key);};
if (typeof structuredClone === 'undefined') {
  globalThis.structuredClone = function (input) {
    var seen = new Map();
    function clone(value) {
      if (value === null || typeof value !== 'object') return value;
      if (seen.has(value)) return seen.get(value);
      if (value instanceof RegExp) return new RegExp(value.source, value.flags);
      if (value instanceof Date) return new Date(value.getTime());
      var result = Array.isArray(value) ? [] : {};
      seen.set(value, result);
      Object.keys(value).forEach(function (key) { result[key] = clone(value[key]); });
      return result;
    }
    return clone(input);
  };
}
