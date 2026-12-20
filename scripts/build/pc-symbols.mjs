// PC symbols share a 24-unit grid and the round caps of Android's path renderer.
const white='#eef5ff', yellow='#ffe563', green='#a7f2b1', red='#ffaaa9';
const square=n=>[n,n];
const path=(d,fill=null,stroke=null,width=2)=>['svgPath',d,fill,stroke,width];
function circle(x,y,r) {
  const k=Math.round(r*.552285*100)/100;
  const point=(u,v)=>Number((x+u).toFixed(2))+' '+Number((y+v).toFixed(2));
  return `M${point(-r,0)}C${point(-r,-k)} ${point(-k,-r)} ${point(0,-r)}`+
    `C${point(k,-r)} ${point(r,-k)} ${point(r,0)}C${point(r,k)} ${point(k,r)} ${point(0,r)}`+
    `C${point(-k,r)} ${point(-r,k)} ${point(-r,0)}Z`;
}
const dots=(r,...points)=>points.map(([x,y])=>circle(x,y,r)).join('');
const box='M5 4H19Q21 4 21 6V18Q21 20 19 20H5Q3 20 3 18V6Q3 4 5 4Z';
const lens=circle(10,10,6.8)+'M15 15L21 21';
const star='M12 2.5L15 8.6L21.7 9.6L16.9 14.3L18 21L12 17.8L6 21L7.1 14.3L2.3 9.6L9 8.6Z';
const shirt='M8 3Q12 9 16 3L22 7L19 12L17 11V21H7V11L5 12L2 7Z';
const hand='M8 13V5C8 2 12 2 12 5V10L18 11Q21 11.5 20 16L18 21H9L3.5 14Q2 11 5 11Z';
const swap='M3 8H20L16 4M21 16H4L8 20';
const tray='M3 14V20H21V14';
const flask='M8 3H16M10 3V9L4.5 17Q2 21 7 21H17Q22 21 19.5 17L14 9V3';
const cross='M12 2V7M12 17V22M2 12H7M17 12H22';
const pointer='M5 3L20 12L13 13L10 20Z';
const marks={
  // Navigation, selection, settings and pause actions.
  play:'M6 4L20 12L6 20Z', plus:'M12 4V20M4 12H20', cancel:'M5 5L19 19M19 5L5 19',
  accept:'M3.5 12.5L9 18L20.5 6', back:'M10 5L3 12L10 19M4 12H21',
  undo:'M9 4L3 10L9 16M4 10H13Q21 10 21 19', redo:'M15 4L21 10L15 16M20 10H11Q3 10 3 19',
  copy:'M7 16H5Q3 16 3 14V5Q3 3 5 3H14Q16 3 16 5V7M8 8H21V21H8Z',
  quill:'M4 15L16 3L21 8L9 20L3 21ZM13 6L18 11',
  down:'M5 9L12 16L19 9', up:'M5 15L12 8L19 15', star, unfavorite:star,
  trash:'M3.5 6H20.5M9 6V3H15V6M6 9L7 21H17L18 9M12 10V17',
  seed:'M5 21H19M12 21V15Q12 5 21 4Q21 13 12 13M12 16Q4 16 3 8Q11 8 12 16',
  sprout:'M4 20L14 10M7 17C5 7 11 5 21 3C20 14 17 20 7 17Z',
  heart:'M12 21L4 13C-2 6 7 0 12 6C17 0 26 6 20 13Z', manaStar:star,
  crown:'M3 6L8 11L12 4L16 11L21 6L19 18H5ZM6 21H18',
  gear:circle(12,12,3)+'M9 5L10 2H14L15 5L18 5L21 9L19 12L21 15L18 19L15 19L14 22H10L9 19H6L3 15L5 12L3 9L6 5Z',
  layout:box+'M3 9H21M9 9V20', view:'M3 4H21V17H3ZM12 17V21M8 21H16',
  sound:'M3 9H7L12 5V19L7 15H3ZM16 9Q19 12 16 15M19 6Q25 12 19 18',
  controls:'M7 6H17Q20 6 21 12L22 17Q22 21 18 18L15 15H9L6 18Q2 21 2 17L3 12Q4 6 7 6ZM6 11H10M8 9V13M15 12H15.1M18 10H18.1',
  mods:'M4 6H10C7 0 17 0 14 6H19V10C24 7 24 17 19 14V20H14C17 14 7 14 10 20H4V15C9 18 9 8 4 11Z',
  music:'M9 17V5L19 3V15'+circle(6,17,3)+circle(16,15,3),
  invite:circle(9,7,4)+'M2 20Q2 14 9 14Q12 14 13 15M18 11V19M14 15H22',
  book:'M12 6Q8 3 2.5 5V19Q8 17 12 20Q16 17 21.5 19V5Q16 3 12 6V20',
  exit:'M10 4H4V20H10M10 12H21M16 7L21 12L16 17',
  trophy:'M7 3H17V9Q17 15 12 15Q7 15 7 9ZM7 5H3Q3 11 7 11M17 5H21Q21 11 17 11M12 15V21M8 21H16',
  house:'M2 11L12 3L22 11M5 9V21H19V9M10 21V14H14V21',
  join:'M14 4H20V20H14M3 12H15M10 7L15 12L10 17',
  globe:circle(12,12,9)+'M3 12H21M12 3C6 9 6 15 12 21C18 15 18 9 12 3Z',
  dice:'M6 3H18Q21 3 21 6V18Q21 21 18 21H6Q3 21 3 18V6Q3 3 6 3ZM8 8H8.2M12 12H12.2M16 16H16.2',
  list:'M4 5H20M4 12H20M4 19H15', knob:circle(12,12,8),
  // Settings, chat and editor marks. The control catalog uses its pixel artwork.
  jump:'M4 12L12 5L20 12M4 20L12 13L20 20',
  hook:circle(15,5,2.5)+'M15 8V15C15 23 4 23 4 15V12L8 15M10 10H20',
  mount:'M4 5Q12 13 20 5L22 11L17 14L15 19H9L7 14L2 11ZM7 14H17',
  heal:flask+'M10 16H14M12 14V18',
  chat:'M6 4H18Q21 4 21 7V14Q21 17 18 17H11L5 21V17Q3 17 3 14V7Q3 4 6 4ZM8 10.5H8.1M12 10.5H12.1M16 10.5H16.1',
  map:'M3 6L9 3L15 6L21 3V18L15 21L9 18L3 21ZM9 3V18M15 6V21',
  smart:pointer+'M17 2V8M14 5H20', manual:pointer, pointer:'M4 3L20 11L13 13L10 20ZM13 13L20 21',
  aim:circle(12,12,6.8)+cross, aimUse:'M4 20L20 4M10 4H20V14M4 14V20H10',
  locked:circle(12,12,9)+'M8 12L11 15L17 9',
  zoomIn:lens+'M7 10H13M10 7V13', search:lens,
  performance:'M5 19V13M12 19V8M19 19V4',
  hand, swapOn:swap, swapOff:swap+'M5 3L19 21',
  move:'M9 5.5L12 2.5L15 5.5M18.5 9L21.5 12L18.5 15M15 18.5L12 21.5L9 18.5M5.5 15L2.5 12L5.5 9',
  keyboard:'M2 5H22V19H2ZM6 9H6.1M10 9H10.1M14 9H14.1M18 9H18.1M6 12H6.1M10 12H10.1M14 12H14.1M18 12H18.1M8 15H16',
  touchpad:box+'M3 15H21M12 15V20', key:circle(12,12,7.5), keyGold:circle(12,12,8.5),
  joystick:circle(14,6,3.5)+'M13 10L11 16M7 13Q3 14 3 17C3 22 21 22 21 17Q21 14 16 13',
  wheel:dots(2.5,[12,4.5],[19.5,12],[12,19.5],[4.5,12])+circle(12,12,2),
  unbound:'M9 3H15M18.5 5L21 9M21 15L18.5 19M15 21H9M5.5 19L3 15M3 9L5.5 5',
  smile:circle(12,12,9)+'M9 10V10.2M15 10V10.2M8 14Q12 19 16 14',
  landscape:box+'M3 16L9 10L14 15L17 12L21 16M16 8H16.3',
  person:circle(12,7,4)+'M4 21Q4 14 12 14Q20 14 20 21Z',
  scissors:circle(6,6,3)+circle(6,18,3)+'M8 8L21 20M8 16L21 4',
  // Inventory, equipment and storage. Keep transfers directional and make
  // single-item and whole-inventory actions distinguishable without colour.
  bag:'M9 6V5Q9 2 12 2Q15 2 15 5V6M4 12Q4 6 10 6H14Q20 6 20 12V19Q20 21 18 21H6Q4 21 4 19ZM8 20V14H16V20',
  returnBag:'M9 6V5Q9 2 12 2Q15 2 15 5V6M4 12Q4 6 10 6H14Q20 6 20 12V21H4ZM9 14L12 11L15 14M12 12V18',
  tools:'M4 20L16 8M9 4Q19 4 21 15L15 9Z', anvil:'M2 6H22L18 11H15V15L19 19H5L9 15V11H6Z',
  shield:'M12 2L20 5V11Q20 17 12 22Q4 17 4 11V5Z',
  plate:'M9 3Q12 9 15 3L21 6V11L18 10L17 20H7L6 10L3 11V6ZM8 10L12 13L16 10',
  shirt, helmet:'M4 11Q4 3 12 3Q20 3 20 11V18L15 21V14L18 11H6L9 14V21L4 18Z',
  hat:'M3 18H21M6 18L7 5H17L18 18M7 13H17',
  boots:'M5 3H14V13L19 15Q21 16 21 20H5ZM5 7H14M5 17H20', trousers:'M6 3H18L20 21H14L12 11L10 21H4ZM6 7H18',
  ring:circle(12,14,6.5)+'M8 7L10 3H14L16 7', pendant:'M4 3L12 12L20 3M12 12L16 16L12 21L8 16Z',
  coin:circle(12,12,8.5)+'M10 10L12 8V16', ammo:'M4 20L19 5M13 5L21 3L19 11M4 15V20H9',
  dye:'M12 2C10 6 5 10 5 14C5 24 19 24 19 14C19 10 14 6 12 2ZM8.5 14Q8.5 17 12 18',
  cart:'M2 6H22L18 16H6ZM7 20H8M16 20H17',
  wisp:'M12 2L15 9L22 12L15 15L12 22L9 15L2 12L9 9Z',
  paw:dots(1.95,[4,10],[9,5.5],[15,5.5],[20,10])+'M6 17Q12 6 18 17Q20 22 12 20Q4 22 6 17Z',
  grid:'M3 3H10V10H3ZM14 3H21V10H14ZM3 14H10V21H3ZM14 14H21V21H14Z',
  blocks:box+'M3 12H21M9 4V12M15 12V20', chair:'M6 21V3H17V12M6 12H19V16H6M18 16V21',
  crystal:'M3 9L7 4H17L21 9L12 21ZM3 9H21M9 9L12 21L15 9',
  misc:dots(2,[5,12],[12,12],[19,12]), sword:'M4 20L8 16M4 12L12 20M6.5 14.5L17 4L21 3L20 7L9.5 17.5',
  pvp:'M3 3L20 20M21 3L4 20M3 14L10 21M14 21L21 14',
  link:'M9 8L12 5C17 0 24 7 19 12L16 15M8 9L5 12C0 17 7 24 12 19L15 16M9 15L15 9',
  eye:'M2 12Q12 -2 22 12Q12 26 2 12Z'+circle(12,12,3),
  hide:'M3 3L21 21M5 8L2 12Q8 20 15 18M9 6Q16 4 22 12L19 16',
  split:'M12 21V13L4 5M12 13L20 5M4 11V5H10M14 5H20V11',
  kit:'M8 7V4H16V7M3 7H21V20H3ZM3 12H21M12 12V15',
  sort:'M7 20V4M3 8L7 4L11 8M17 4V20M13 16L17 20L21 16', stack:'M3 7L12 3L21 7L12 11ZM3 12L12 16L21 12M3 17L12 21L21 17',
  chest:'M3 10Q3 6 7 6H17Q21 6 21 10V20H3ZM3 12H21M12 12V15',
  nearby:'M3 11H21V21H3ZM3 15H21M12 15V17M6 5Q12 0 18 5M9 8Q12 5 15 8',
  deposit:tray+'M12 3V15M7 10L12 15L17 10', loot:tray+'M12 15V3M7 8L12 3L17 8',
  depositAll:tray+'M8 3V14M5 11L8 14L11 11M16 3V14M13 11L16 14L19 11',
  lootAll:tray+'M8 14V3M5 6L8 3L11 6M16 14V3M13 6L16 3L19 6',
  restock:tray+'M4 8H20M16 4L20 8L16 12', ruler:'M3 7H21V17H3ZM8 7V11M12 7V10M16 7V11',
  lock:'M7 10V7C7 1 17 1 17 7V10M5 10H19V21H5ZM12 14V17'
};

const colours={play:green,plus:green,accept:green,cancel:red,heart:'#ff929e',manaStar:'#92d8ff',
  star:yellow,keyGold:yellow,locked:yellow,smart:yellow,swapOn:green,heal:red};
const solid=new Set(['heart','manaStar','keyGold','star','knob','key','play','wheel','paw','misc']);
const heavy=new Set(['accept','cancel','plus','jump','performance','move','back']);
export function pcSymbol(name,size=square(60)) {
  const d=marks[name];
  if(!d)throw Error('Unknown PC symbol '+name);
  const colour=colours[name]??white;
  const fill=solid.has(name)?colour:null;
  const width=heavy.has(name)?2.6:fill?0.8:2;
  const ops=[];
  if(name==='knob')ops.push(path(d,null,'#b3152241',width+1.4));
  ops.push(path(d,fill,colour,width));
  return [size,square(24),ops];
}
