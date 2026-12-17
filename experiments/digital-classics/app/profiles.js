const profiles=[
 {name:"Original",model:"GC100 reference",about:"Full-size reference.",mp:16},
 {name:"C-2004",model:"Canon PowerShot · A series",about:"Warm whites, punchy red and crisp edges.",mp:4,cast:[1.078,1.020,.948],sat:1.13,curve:1.15,black:2,red:.14,green:-.02,sky:.01,vig:.08,sharp:1.03,soft:.10,fringe:.80,barrel:.007,noise:5.0,chroma:2.4,q:.88},
 {name:"IX-07",model:"Canon Digital IXUS",about:"Bright midtones, pink highlights and glossy color.",mp:7.1,cast:[1.048,.995,1.02],sat:1.21,curve:1.12,black:0,red:.065,green:.02,sky:.10,vig:.13,sharp:.64,soft:.20,fringe:.40,barrel:.004,noise:3.8,chroma:1.6,q:.90},
 {name:"S-2005",model:"Sony Cyber-shot",about:"Cool whites, dense blacks and bright cobalt blues.",mp:5.1,cast:[.944,1,1.107],sat:1.17,curve:1.26,black:0,red:0,green:-.02,sky:.22,vig:.095,sharp:1.12,soft:.08,fringe:.85,barrel:.006,noise:5.3,chroma:3,q:.86},
 {name:"N-2003",model:"Nikon Coolpix",about:"Earthier greens, restrained reds and visible sharpening.",mp:3.2,cast:[1.013,1.033,.95],sat:.84,curve:1.05,black:5,red:-.028,green:.115,sky:-.04,vig:.16,sharp:1.33,soft:.10,fringe:1.28,barrel:.012,noise:6.8,chroma:3.4,q:.83},
 {name:"F-2006",model:"Fujifilm FinePix",about:"Open shadows, deep green and soft warm skin.",mp:6.3,cast:[1.037,1.018,.994],sat:1.08,curve:.96,black:3,red:.02,green:.19,sky:.10,vig:.07,sharp:.25,soft:.27,fringe:.53,barrel:.006,noise:3.3,chroma:2.7,q:.90},
 {name:"K-2002",model:"Kodak EasyShare",about:"Honey-yellow light, lively reds and short highlights.",mp:3.1,cast:[1.122,1.032,.864],sat:1.29,curve:1.18,black:4,red:.095,green:.055,sky:-.06,vig:.155,sharp:.49,soft:.28,fringe:1.05,barrel:.012,noise:7.4,chroma:4.1,q:.79},
 {name:"VGA-99",model:"VGA compact",about:"640-pixel long edge, violet fringing and blocky color.",mp:.3,cast:[1.018,.963,1.046],sat:.78,curve:1.37,black:9,red:0,green:-.03,sky:.01,vig:.26,sharp:.35,soft:.42,fringe:1.68,barrel:.026,noise:11.3,chroma:7.9,q:.49},
 {name:"PHONE-08",model:"Early camera phone",about:"Hard edges, smeared textures, green shadows and clipped whites.",mp:1.92,cast:[.934,1.037,1.027],sat:.86,curve:1.39,black:1,red:.015,green:.02,sky:.03,vig:.22,sharp:1.68,soft:.78,fringe:1.40,barrel:.014,noise:8.7,chroma:5.3,q:.59}
];
const controls=[[0,1,3,3,3,0,0],[0,0,4,4,4,3,0],[1,0,4,3,4,1,-1],[-1,1,4,4,4,-2,-1],[-1,1,3,4,2,0,2],[0,1,1,2,4,1,1],[1,0,3,4,5,4,1],[1,0,1,5,2,-1,-2],[-1,0,5,5,3,-3,1]];
const tune=[0,0,.117,-.083,-.04,.012,.082,.132,-.065];
const labels=["Reference","C-2004","IX-07","S-2005","N-2003","F-2006","K-2002","VGA-99","PHONE-08"];
