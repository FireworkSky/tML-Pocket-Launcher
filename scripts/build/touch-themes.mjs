// Compile both built-in interfaces in lockstep. Layout snapshots, user
// overrides and PE imports continue to address the original texture names.
import { readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { icon, editorMove } from './touch-glyphs.mjs';
import { button, roundButton, imprint, joystick, calamity, thorn } from './calamity-art.mjs';
import { pcSymbol } from './pc-symbols.mjs';
import { interfaceFrame } from './interface-frames.mjs';
import { interfaceSymbolName, calamitySymbol } from './interface-symbols.mjs';
import { calamitySetting } from './settings-art.mjs';
import { radialDial, radialDivider, radialFocus, radialGlyph, radialHub } from './radial-art.mjs';
import { gold } from './pixel-tile.mjs';

const stock=JSON.parse(readFileSync(0,'utf8'));
const target=process.argv[2];
const actions={
  Jump:'jump', GrappleHook:'hook', GrappleHookIdle:'hook', Mount:'mount',
  Heal:'heal', Mana:'mana', Buff:'buff', QuickPotions:'potions', Chat:'chat', Map:'map',
  SmartCursor:'smart', SmartCursorOff:'manual', TargetLockOn:'locked', TargetLockOff:'target',
  ZoomIn:'zoomIn', ZoomInPlus:'zoomIn', ZoomOut:'zoomOut', ZoomPair:'zooms',
  AimOnlyMode:'aim', AimUseMode:'aimUse', BackpackIcon:'bag', Settings:'gear'
};
const layers={
  PhoneJumpGlyph:'jump', MoveJumpHint:'jump', MoveJumpHintOriginal:'jump',
  PhoneGrappleGlyph:'hook', PhoneEmptyGrappleGlyph:'hook', PhoneMountGlyph:'mount',
  PhoneZoomInGlyph:'zoomIn', PhoneZoomOutGlyph:'zoomOut', PhoneInventoryGlyph:'bag',
  PhoneMenuGlyph:'gear', PhoneAimCross:'aim', PhoneAimModeGlyph:'aimUse', PerformanceGlyph:'performance',
  PhoneInteractGlyph:'hand', DirectTouchGlyph:'hand', PhoneTargetGlyph:'target', PhoneTargetLockedGlyph:'locked',
  PhoneSmartCursorGlyph:'manual', PhoneSmartCursorOnGlyph:'smart', ChatBubble:'chat',
  MapStyle:'pin', RadialBuff:'buff', DirectionalArrowsOriginal:'move',
  PhoneSwapGlyph:'swap', DashGlyph:'dash', DashGlyphLeft:'dashLeft', TrackpadGlyph:'pointer', KeyboardGlyph:'keyboard'
};
const sizes=n=>[n,n];
// The backing bitmap is an integer multiple of the original grid to avoid
// interpolation at native game scale. Each complete button is a single tile.
const art=(tile,scale=3)=>[sizes(tile.n*scale),sizes(tile.n),[tile.op()]];
const fills={PhoneGreenCircle:'green',PhonePurpleCircle:'purple',PhoneTealCircle:'teal',
  PhoneYellowCircle:'yellow',PhonePressedCircle:'yellow',ItemButtonFrame:'purple'};
const sticks=new Set(['JoystickPad','JoystickPadOriginal','JoystickFrame','JoystickBase',
  'PhoneGrapplePad','PhoneRadialRing','JoystickKnob','JoystickKnobBaseOriginal','AttackAimOnly','AttackAimUse']);
const pcMenuIcons={
  PauseResume:'play',PauseSettings:'gear',PauseControls:'controls',PauseAchievements:'trophy',
  PauseJourney:'wisp',PauseBestiary:'book',PauseInvite:'invite',PauseSaveExit:'exit',
  Tab0:'gear',Tab1:'layout',Tab2:'view',Tab3:'sound',Tab4:'controls',Tab5:'hand',Tab6:'controls',
  Tab7:'mods',CharacterVoice:'music',AddServerIcon:'plus',HostIcon:'house',LocalIcon:'house',
  RemoteIcon:'globe',JoinIcon:'join',ExpandDown:'down',ExpandUp:'up',WorldDice:'dice',
  CharacterInfo:'list',WorldGeneral:'list'
};
const pcChatIcons={Close:'cancel',Emote:'smile',Category0:'smile',Category1:'scissors',Category2:'bag',
  Category3:'landscape',Category4:'person',Category5:'paw',Category6:'crown'};

function build(path,recipe,themed) {
  const [group,k]=path.split('/');
  const [size]=recipe;
  if(group==='Items') return art(icon(({Item_28:'heal',Item_110:'mana',Item_2349:'buff'})[k],themed));
  if(group==='MobileControls') {
    if(k==='PhoneRadialGlyph')return art(radialGlyph(themed));
    // Older manifests resolve PhoneGrapplePad through JoystickBase. Keep
    // both names identical without changing the movement and aim pads.
    if(themed&&(k==='PhoneGrapplePad'||k==='JoystickBase'))return art(button(),6);
    if(sticks.has(k)) return art(joystick(k,themed));
    if(fills[k])return art(themed?button(/Pressed|Yellow/.test(k)):roundButton(fills[k]));
    if(actions[k]){
      const kind=actions[k],mark=icon(kind,themed);
      const fill=['hook','mount'].includes(kind)?'green':
        ['heal','mana','buff'].includes(kind)?'purple':'teal';
      const plate=themed?button(k==='TargetLockOn'):roundButton(fill);
      return art(imprint(plate,mark));
    }
  }
  if(group==='MobileHud'&&!themed&&pcChatIcons[k])return pcSymbol(pcChatIcons[k],size);
  if(group==='MobileHud' && k==='Toolbar' && themed)return art(button());
  if(group==='MobileHud' && /^(Map|Minimap|Chat)(Selected)?$/.test(k)) {
    const kind=k.startsWith('Chat')?'chat':k.startsWith('Map')?'map':'pin';
    const tile=icon(kind,themed);
    if(k.endsWith('Selected')) {
      // A warm illuminated edge keeps the state legible on both backgrounds.
      tile.outline(gold[5],1);
    }
    return art(tile);
  }
  if(!themed&&(group==='MenuChrome'||group==='MobileMenu')&&pcMenuIcons[k])
    return pcSymbol(pcMenuIcons[k],group==='MenuChrome'||k.startsWith('Pause')?sizes(60):size);
  if(themed&&(group==='MenuChrome'||group==='MobileMenu'&&k.startsWith('Pause'))) {
    const symbol=calamitySetting(k);
    if(symbol)return art(symbol);
  }
  if(group==='MobileControls' && layers[k])return art(icon(layers[k],themed));
  if(group==='MobileMenu' && k==='EditorRadialRing')return art(joystick(k,themed));
  // EditorMove is also the live Edit Current Page button in control-textures.json.
  if(!themed&&path==='MobileMenu/EditorMove')return art(editorMove());
  if(!themed&&path==='MobileHud/Toolbar')return [sizes(90),recipe[1],recipe[2]];
  const frame=interfaceFrame(group,k,size,themed);
  if(frame)return frame;
  const symbol=interfaceSymbolName(group,k);
  if(symbol)return themed?art(calamitySymbol(symbol)):pcSymbol(symbol);
  // Nine-slice edges and sheet UVs reference absolute pixels.
  return themed?calamity(path,recipe):recipe;
}

const pc={},mod={};
for(const [path,recipe] of Object.entries(stock)) {
  pc[path]=build(path,recipe,false);
  mod[path]=build(path,recipe,true);
}
for(const [pack,red] of [[pc,false],[mod,true]]) {
  pack['Radial/Dial']=art(radialDial(red),2);
  pack['Radial/Hub']=art(radialHub(red));
  pack['Radial/Divider']=art(radialDivider(red));
  for(let count=4;count<=12;count++)
    pack['Radial/Focus'+count]=art(radialFocus(red,count),2);
}
// These two composite actions have no standalone symbol in the PE manifest.
// Reuse the exact inset of the stock button when its frame changes shape.
for(const name of ['ZoomPair','QuickPotions']) {
  pc['ControlInsets/'+name]=art(icon(actions[name],false));
  mod['ControlInsets/'+name]=art(icon(actions[name],true));
}
// These existing PE layers now have a separate settings drawing in each
// built-in theme. Keep the control editor's MobileMenu copies independent.
for(const name of ['Row','PreviewSelected','ToggleOff','CharacterVoice']) {
  const path='MenuChrome/'+name;
  const recipe=stock['MobileMenu/'+name];
  pc[path]=build(path,recipe,false);
  mod[path]=build(path,recipe,true);
}
// These icons double as in-world controls. Give the PC menus their own
// copies so changing a menu mark never replaces a gameplay texture.
for(const name of ['TrackpadGlyph','PerformanceGlyph','PhoneZoomInGlyph','KeyboardGlyph',
  'PhoneSmartCursorOnGlyph','PhoneJumpGlyph','PhoneAimModeGlyph','PhoneSmartCursorGlyph',
  'PhoneTargetLockedGlyph','PhoneAimCross'])
  pc['MenuIcons/MobileControls/'+name]=pcSymbol(layers[name]);
pc['MenuIcons/MobileHud/Map']=pcSymbol('map');
pc['MenuIcons/MobileHud/Chat']=pcSymbol('chat');
pc['MenuIcons/MobileMenu/EditorMove']=pcSymbol('move');
pc['MenuIcons/MobileHud/Toolbar']=interfaceFrame('MobileHud','Toolbar',sizes(90),false);
mod['MobileHud/Thorn']=art(thorn(),2);
mod['MobileHud/ToolbarSelected']=art(button(true));
for(const [name,id] of Object.entries({LootAllToBag:'LootAll',DepositAllToChest:'DepositAll',RestockBackpack:'Restock'}))
  mod['MobileInventory/'+name]=mod['MobileInventory/'+id];
writeFileSync(target,JSON.stringify(pc));
writeFileSync(join(dirname(target),'calamity-drawings.json'),JSON.stringify(mod));
