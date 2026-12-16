// Closure-bound callbacks: interpreter callbacks may be invoked with their own `this` value.
var __vmCodes=[],__vmReturn=null;
async function runBotGuard(data) {
    var script=data.interpreterJavascript.privateDoNotAccessOrElseSafeScriptWrappedValue;
    if(!script) throw new Error('Interpreter script missing');
    new Function(script)();
    var machine=globalThis[data.globalName] || window[data.globalName];
    if(!machine || !machine.a) throw new Error('VM not found');
    var functions={};
    var returned=await machine.a(data.program,function(snapshot,shutdown,event,camera){
        functions.snapshot=snapshot;functions.shutdown=shutdown;
    },true,undefined,function(){},[[],[]],undefined,false,[function(){},function(code){if(typeof code==='number'&&__vmCodes.length<12)__vmCodes.push(code);},function(){},function(){},function(){}]);
    __vmReturn={type:typeof returned,array:Array.isArray(returned),length:Array.isArray(returned)?returned.length:0};
    var deadline=__clock()+8000;
    while(!functions.snapshot && __clock()<deadline) await new Promise(function(resolve){setTimeout(resolve,5);});
    if(!functions.snapshot) throw new Error('Snapshot callback missing');
    var signals=[];
    var response=await new Promise(function(resolve){functions.snapshot(resolve,[undefined,undefined,signals,undefined]);});
    return {webPoSignalOutput:signals,botguardResponse:response};
}
var __tokenMinter=null;
async function initializePoMinter(signals,integrity) {
    if(__tokenMinter) return;
    if(typeof signals[0]!=='function') throw new Error('Token minter missing');
    var factory=signals[0];
    var callback=await factory(integrity);
    if(typeof callback!=='function') throw new Error('Token minter rejected');
    __tokenMinter=callback;
}
async function obtainPoToken(identifier) {
    if(typeof __tokenMinter!=='function') throw new Error('Token minter is not ready');
    var token=await __tokenMinter(identifier);
    if(!(token instanceof Uint8Array)) throw new Error('Token result invalid');
    return token;
}
