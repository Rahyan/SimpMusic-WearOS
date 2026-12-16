// Keep the DOM's browser objects and their prototypes together. A plain host navigator
// is not a DOM Navigator, even when it has the same user-agent string.
var __browserAgent=navigator.userAgent;
var browser=new jsdom.JSDOM('<!DOCTYPE html><html><head></head><body></body></html>',{url:'https://www.youtube.com/',referrer:'https://www.youtube.com/'}).window;
document=browser.document;
['Node','Element','HTMLElement','Document','HTMLDocument','HTMLIFrameElement','HTMLCanvasElement','HTMLDivElement','Event','EventTarget','MutationObserver'].forEach(function(k){if(browser[k])globalThis[k]=browser[k];});
window=browser;self=window;top=window;parent=window;location=window.location;origin=window.origin;
window.setTimeout=setTimeout;window.setInterval=setInterval;window.clearTimeout=clearTimeout;window.clearInterval=clearInterval;
window.performance=performance;window.screen=screen;window.atob=atob;window.btoa=btoa;
globalThis.URL=window.URL;window.isSecureContext=true;
navigator=window.navigator;
Object.defineProperty(navigator,'userAgent',{value:__browserAgent,configurable:true});
Object.defineProperty(navigator,'platform',{value:'MacIntel',configurable:true});
// Window getters may ignore assignment. Share their actual DOM objects instead of
// leaving a second, incompatible host object visible through the global scope.
screen=window.screen;
innerWidth=window.innerWidth;innerHeight=window.innerHeight;
outerWidth=window.outerWidth;outerHeight=window.outerHeight;devicePixelRatio=window.devicePixelRatio;
getComputedStyle=window.getComputedStyle.bind(window);
addEventListener=window.addEventListener.bind(window);removeEventListener=window.removeEventListener.bind(window);
localStorage=window.localStorage;sessionStorage=window.sessionStorage;
var __secureRandomValues=crypto.getRandomValues;
window.crypto.getRandomValues=__secureRandomValues;crypto=window.crypto;
performance=window.performance;
if(typeof performance.getEntriesByType!=='function')performance.getEntriesByType=function(){return [];};
