// Data-only normalization adapted from BgUtils parseLooseJSON (MIT; see BGUTILS-LICENSE.txt).
// Never evaluate the homepage object as JavaScript.
function parsePublicPageData(source) {
    var text=source.replace(/,\s*([\]}])/g,'$1');
    text=text.replace(/'((?:[^'\\]|\\[\s\S])*)'/g,function(_,inner){return JSON.stringify(inner.replace(/\\'/g,"'"));});
    text=text.replace(/([{,]\s*)([a-zA-Z0-9_$]+)\s*:/g,'$1"$2":');
    function normalize(value,depth) {
        if(depth>64) throw new Error('Page data nesting limit');
        if(typeof value==='string') {
            var decoded=value.replace(/\\x([0-9A-Fa-f]{2})/g,function(_,hex){return String.fromCharCode(parseInt(hex,16));});
            var trimmed=decoded.trim();
            if(trimmed[0]==='{'||trimmed[0]==='[') {
                try{return normalize(JSON.parse(decoded),depth+1);}catch(_){}
            }
            return decoded;
        }
        if(Array.isArray(value)) return value.map(function(v){return normalize(v,depth+1);});
        if(value&&typeof value==='object') Object.keys(value).forEach(function(key){value[key]=normalize(value[key],depth+1);});
        return value;
    }
    return normalize(JSON.parse(text),0);
}
function publicPageChallenge(source) {
    var parsed=parsePublicPageData(source),challenge=parsed.R&&parsed.R.bgChallenge;
    if(!challenge||typeof challenge.program!=='string'||typeof challenge.globalName!=='string'||!challenge.interpreterUrl)
        throw new Error('Page challenge is incomplete');
    return {program:challenge.program,globalName:challenge.globalName,
        interpreterJavascript:{privateDoNotAccessOrElseSafeScriptWrappedValue:null,
            privateDoNotAccessOrElseTrustedResourceUrlWrappedValue:challenge.interpreterUrl.privateDoNotAccessOrElseTrustedResourceUrlWrappedValue}};
}
