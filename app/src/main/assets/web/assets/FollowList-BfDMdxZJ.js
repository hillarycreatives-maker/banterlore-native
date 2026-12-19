import{b6 as z,af as C,M as P,E as U,_ as q,j as e,P as A,V as $,R as B,b2 as I,s as a,ak as T}from"./index-BlZXKlh4.js";
import{r as t,A as M,aM as O,aq as R,ac as x,L as G,U as H}from"./vendor-lucide-DK1Ma6XY.js";
import"./vendor-recharts-DYZCVu2z.js";
import"./vendor-framer-DK7bNqiV.js";
import"./vendor-supabase-f4bNl52y.js";
import"./vendor-firebase-CGblQaaN.js";

const VALID_TABS=["followers","following","friends","subscribers"];
const PLACEHOLDER_USERNAMES=["user","anonymous","banterlore member","banterlore_member","member"];
const uniq=arr=>Array.from(new Set((arr||[]).map(v=>v==null?"":String(v).trim()).filter(Boolean)));
const chunk=(arr,size)=>{const out=[];for(let i=0;i<arr.length;i+=size)out.push(arr.slice(i,i+size));return out};

const safeRpc=async(name,params)=>{
  try{
    const res=await a.rpc(name,params);
    if(res&&!res.error)return res.data;
  }catch{}
  return null;
};

const fetchProfilesByIds=async ids=>{
  const clean=uniq(ids);
  if(clean.length===0)return[];
  const byAnyId=new Map();
  const addRow=row=>{
    if(!row)return;
    const uid=row.user_id||row.id;
    if(!uid)return;
    const normalized={
      id:row.id||uid,
      user_id:uid,
      display_name:row.display_name||row.username||"",
      username:row.username||"",
      avatar_url:row.avatar_url||null,
      is_verified:!!row.is_verified
    };
    if(row.user_id)byAnyId.set(String(row.user_id),normalized);
    if(row.id)byAnyId.set(String(row.id),normalized);
  };

  for(const part of chunk(clean,50)){
    try{
      const filter=`user_id.in.(${part.join(",")}),id.in.(${part.join(",")})`;
      const{data,error}=await a
        .from("profiles")
        .select("id, user_id, display_name, avatar_url, username, is_verified")
        .or(filter);
      if(!error&&Array.isArray(data)){
        data.forEach(addRow);
      }
    }catch{}
  }

  // Fallback RPC for any IDs missing from direct table read (RLS or id/user_id mismatch)
  const missing=clean.filter(id=>!byAnyId.has(id));
  if(missing.length>0){
    const rpcTargets=missing.slice(0,60);
    await Promise.all(rpcTargets.map(async id=>{
      const d=await safeRpc("get_public_profile",{_user_id:id});
      const row=Array.isArray(d)?d[0]:d;
      if(row)addRow(row);
    }));
  }

  return{rows:Array.from(new Set(byAnyId.values())),map:byAnyId};
};

const fetchVerifiedSet=async ids=>{
  const clean=uniq(ids);
  const set=new Set();
  if(clean.length===0)return set;
  for(const part of chunk(clean,80)){
    try{
      const{data,error}=await a.from("verification_badges").select("user_id").in("user_id",part);
      if(!error&&Array.isArray(data)){
        data.forEach(r=>{if(r&&r.user_id)set.add(String(r.user_id))});
      }
    }catch{}
  }
  return set;
};

const Z=()=>{
  const{userId:i}=z();
  const[g,N]=C();
  const c=P();
  const{user:f}=U();

  const initialTab=VALID_TABS.includes(g.get("tab"))?g.get("tab"):"followers";
  const[r,v]=t.useState(initialTab);
  const[p,h]=t.useState([]);
  const[L,m]=t.useState(!0);
  const[errMsg,setErrMsg]=t.useState("");
  const[j,E]=t.useState(new Set());
  const[F,_]=t.useState(!0);
  const[counts,setCounts]=t.useState({followers:0,following:0,friends:0,subscribers:0});
  const[lists,setLists]=t.useState({followers:[],following:[],friends:[],subscribers:[]});
  const[reloadTick,setReloadTick]=t.useState(0);

  const isMeId=id=>{
    if(!id||!f)return!1;
    if(f.id===id)return!0;
    if(typeof window<"u"&&typeof window.__banterLoreIsMe==="function"){
      try{if(window.__banterLoreIsMe(id,f.id))return!0}catch{}
    }
    return!1;
  };
  const d=isMeId(i)||(typeof window<"u"&&window.__banterLoreProfileId===i&&!!f);

  t.useEffect(()=>{
    N({tab:r},{replace:!0});
  },[r,N]);

  t.useEffect(()=>{
    const tParam=g.get("tab");
    if(tParam&&VALID_TABS.includes(tParam)&&tParam!==r){
      v(tParam);
    }
  },[g]);

  // Load canonical target IDs, counts, followers, following, mutual friends, and subscribers
  t.useEffect(()=>{
    if(!i)return;
    if(!d&&q(i)){c("/",{replace:!0});return}
    let cancelled=!1;

    (async()=>{
      m(!0);
      setErrMsg("");
      try{
        // 1. Resolve canonical user_id + profiles.id + show_subscribers_list
        let profRow=null;
        try{
          const{data}=await a
            .from("profiles")
            .select("id, user_id, show_subscribers_list")
            .or(`user_id.eq.${i},id.eq.${i}`)
            .limit(1)
            .maybeSingle();
          profRow=data||null;
        }catch{}
        if(!profRow){
          const rpcD=await safeRpc("get_public_profile",{_user_id:i});
          profRow=(Array.isArray(rpcD)?rpcD[0]:rpcD)||null;
        }

        const cids=uniq([i,profRow&&profRow.user_id,profRow&&profRow.id]);
        const isSelfResolved=d||cids.some(isMeId);
        const canShowSubs=isSelfResolved||!!(profRow&&profRow.show_subscribers_list);
        if(!cancelled)_((profRow&&profRow.show_subscribers_list)===!0);

        // 2. Fetch followers, following, subscribers (rows + exact head counts) and get_follow_counts in parallel
        const targetUid=(profRow&&profRow.user_id)||i;
        const[
          followersRes,
          followingRes,
          subsCountRes,
          subsRowsRes,
          rpcCounts
        ]=await Promise.all([
          a.from("follows").select("follower_id").in("following_id",cids).limit(1000),
          a.from("follows").select("following_id").in("follower_id",cids).limit(1000),
          a.from("subscriptions").select("id",{count:"exact",head:!0}).in("subscribed_to_id",cids),
          canShowSubs?a.from("subscriptions").select("subscriber_id").in("subscribed_to_id",cids).limit(1000):Promise.resolve({data:[],error:null}),
          safeRpc("get_follow_counts",{p_user_id:targetUid})
        ]);

        const cidSet=new Set(cids);
        const rawFollowers=uniq((followersRes&&!followersRes.error&&Array.isArray(followersRes.data)?followersRes.data:[]).map(u=>u.follower_id).filter(id=>id&&!cidSet.has(id)));
        const rawFollowing=uniq((followingRes&&!followingRes.error&&Array.isArray(followingRes.data)?followingRes.data:[]).map(u=>u.following_id).filter(id=>id&&!cidSet.has(id)));
        const rawSubscribers=uniq((subsRowsRes&&!subsRowsRes.error&&Array.isArray(subsRowsRes.data)?subsRowsRes.data:[]).map(u=>u.subscriber_id).filter(id=>id&&!cidSet.has(id)));

        // If followersRes/followingRes both errored, show retry state instead of false empty state
        if((followersRes&&followersRes.error)&&(followingRes&&followingRes.error)){
          if(!cancelled){
            setErrMsg("Couldn't load connections right now. Please try again.");
            m(!1);
          }
          return;
        }

        // 3. Hydrate profiles once for the union of all lists so id/user_id mismatches still resolve & match as friends!
        const allIds=uniq([...rawFollowers,...rawFollowing,...rawSubscribers]);
        const{map:profileMap}=allIds.length>0?await fetchProfilesByIds(allIds):{map:new Map()};
        const canonOf=id=>{
          const pr=profileMap.get(String(id));
          return(pr&&pr.user_id)||String(id);
        };
        const buildUsers=idList=>{
          const out=[];
          const seen=new Set();
          for(const rawId of idList){
            const pr=profileMap.get(String(rawId));
            const key=(pr&&pr.user_id)||String(rawId);
            if(seen.has(key)||cidSet.has(key))continue;
            seen.add(key);
            if(pr){
              out.push(pr);
            }else{
              out.push({id:key,user_id:key,display_name:"BanterLore Member",username:"",avatar_url:null,is_verified:!1});
            }
          }
          return T(out,l=>l.user_id,l=>l.username);
        };

        const followerUsers=buildUsers(rawFollowers);
        const followingUsers=buildUsers(rawFollowing);
        const subscriberUsers=buildUsers(rawSubscribers);

        // Compute mutual follows (Friends) using canonical user_ids
        const followerCanonSet=new Set(rawFollowers.map(canonOf));
        const followingCanonSet=new Set(rawFollowing.map(canonOf));
        const mutualIds=uniq([...followerCanonSet].filter(id=>followingCanonSet.has(id)&&!cidSet.has(id)));
        const friendUsers=buildUsers(mutualIds);

        // 4. Fetch verification badges across all canonical + alt IDs
        const badgeQueryIds=uniq([...allIds,...followerUsers.flatMap(u=>[u.user_id,u.id]),...followingUsers.flatMap(u=>[u.user_id,u.id]),...subscriberUsers.flatMap(u=>[u.user_id,u.id])]);
        const badgeSet=await fetchVerifiedSet(badgeQueryIds);
        [...followerUsers,...followingUsers,...subscriberUsers].forEach(u=>{
          if(u&&u.is_verified&&u.user_id)badgeSet.add(String(u.user_id));
        });

        // Use highest trustworthy count (list length or exact/RPC count)
        const rpcFollowerCount=(rpcCounts&&typeof rpcCounts.followers_count==="number")?rpcCounts.followers_count:0;
        const rpcFollowingCount=(rpcCounts&&typeof rpcCounts.following_count==="number")?rpcCounts.following_count:0;
        const subsExactCount=(subsCountRes&&typeof subsCountRes.count==="number")?subsCountRes.count:0;

        const nextLists={
          followers:followerUsers,
          following:followingUsers,
          friends:friendUsers,
          subscribers:subscriberUsers
        };
        const nextCounts={
          followers:Math.max(followerUsers.length,rpcFollowerCount),
          following:Math.max(followingUsers.length,rpcFollowingCount),
          friends:friendUsers.length,
          subscribers:Math.max(subscriberUsers.length,subsExactCount)
        };

        if(!cancelled){
          setLists(nextLists);
          setCounts(nextCounts);
          E(badgeSet);
          h(nextLists[r]||[]);
          m(!1);
        }
      }catch(err){
        if(!cancelled){
          setErrMsg("Couldn't load connections right now. Please try again.");
          m(!1);
        }
      }
    })();

    return()=>{cancelled=!0};
  },[i,d,c,reloadTick]);

  // Switch active list immediately when changing tabs without re-fetching everything
  t.useEffect(()=>{
    h(lists[r]||[]);
  },[r,lists]);

  const V=[
    {key:"followers",label:"Followers",count:counts.followers,icon:O},
    {key:"following",label:"Following",count:counts.following,icon:R},
    {key:"friends",label:"Friends",count:counts.friends,icon:O},
    {key:"subscribers",label:"Subscribers",count:counts.subscribers,icon:x}
  ];
  const D=r==="subscribers"&&!d&&!F;

  return e.jsxDEV("div",{className:"min-h-screen bg-background pb-20",children:[
    e.jsxDEV("div",{className:"sticky top-0 z-20 bg-background/95 backdrop-blur border-b border-border",children:[
      e.jsxDEV("div",{className:"px-3 py-3 flex items-center gap-2 max-w-lg mx-auto",children:[
        e.jsxDEV("button",{
          onClick:()=>A(c,i?`/user/${i}`:"/"),
          "aria-label":"Back to profile",
          className:"w-10 h-10 rounded-full bg-muted/60 flex items-center justify-center text-foreground",
          children:e.jsxDEV(M,{size:16},void 0,!1)
        },void 0,!1),
        e.jsxDEV("h1",{className:"font-heading text-sm uppercase tracking-wider flex-1",children:"Connections"},void 0,!1)
      ]},void 0,!0),
      e.jsxDEV("div",{className:"grid grid-cols-4 max-w-lg mx-auto",children:V.map(s=>{
        const n=s.icon,b=r===s.key;
        return e.jsxDEV("button",{
          onClick:()=>v(s.key),
          className:`flex flex-col items-center justify-center gap-0.5 py-2 px-1 text-[10px] font-bold uppercase tracking-wide border-b-2 transition-colors min-h-[48px] ${b?"text-primary border-primary":"text-muted-foreground border-transparent"}`,
          children:[
            e.jsxDEV("span",{className:"flex items-center gap-1",children:[
              e.jsxDEV(n,{size:11},void 0,!1),
              e.jsxDEV("span",{className:"tabular-nums",children:s.count},void 0,!1)
            ]},void 0,!0),
            e.jsxDEV("span",{className:"truncate max-w-full",children:s.label},void 0,!1)
          ]
        },s.key,!0)
      })},void 0,!1)
    ]},void 0,!0),
    e.jsxDEV("div",{className:"max-w-lg mx-auto px-3 py-3",children:
      L?e.jsxDEV("div",{className:"flex items-center justify-center py-16",children:e.jsxDEV(G,{size:20,className:"animate-spin text-muted-foreground"},void 0,!1)},void 0,!1)
      :errMsg?e.jsxDEV("div",{className:"text-center py-16 space-y-3",children:[
        e.jsxDEV("p",{className:"text-sm text-muted-foreground",children:errMsg},void 0,!1),
        e.jsxDEV("button",{
          onClick:()=>setReloadTick(n=>n+1),
          className:"px-4 py-2 rounded-full bg-primary text-primary-foreground text-xs font-bold",
          children:"Try again"
        },void 0,!1)
      ]},void 0,!0)
      :D?e.jsxDEV("div",{className:"text-center py-16 text-muted-foreground text-sm space-y-1.5",children:[
        e.jsxDEV(x,{size:28,className:"mx-auto mb-2 opacity-40"},void 0,!1),
        e.jsxDEV("p",{className:"font-semibold text-foreground",children:`${counts.subscribers} ${counts.subscribers===1?"subscriber":"subscribers"}`},void 0,!1),
        e.jsxDEV("p",{children:"This user keeps their subscriber list private."},void 0,!1)
      ]},void 0,!0)
      :p.length===0?e.jsxDEV("div",{className:"text-center py-16 text-muted-foreground text-sm",children:
        r==="friends"?"No mutual friends yet.":r==="followers"&&counts.followers>0?"Followers are temporarily unavailable.":"No users to show."
      },void 0,!1)
      :e.jsxDEV("ul",{className:"divide-y divide-border/60",children:p.map(s=>e.jsxDEV("li",{className:"flex items-center gap-3 py-2.5",children:[
        e.jsxDEV("button",{
          onClick:()=>{B(`/user/${i}/connections?tab=${r}`);c(`/user/${s.user_id}`)},
          className:"flex items-center gap-3 flex-1 min-w-0 text-left",
          children:[
            s.avatar_url
              ?e.jsxDEV("img",{src:s.avatar_url,alt:"",className:"w-11 h-11 rounded-full object-cover"},void 0,!1)
              :e.jsxDEV("div",{className:"w-11 h-11 rounded-full bg-muted flex items-center justify-center",children:e.jsxDEV(H,{size:16,className:"text-muted-foreground"},void 0,!1)},void 0,!1),
            e.jsxDEV("div",{className:"min-w-0",children:[
              e.jsxDEV("div",{className:"flex items-center gap-1",children:[
                e.jsxDEV("span",{className:"text-sm font-bold truncate",children:(typeof window<"u"&&window.__banterLoreCleanName)?window.__banterLoreCleanName(s.display_name,s.username,"BanterLore Member"):((s.display_name&&s.display_name.trim())||"BanterLore Member")},void 0,!1),
                (j.has(String(s.user_id))||(s.id&&j.has(String(s.id))))&&e.jsxDEV($,{size:14},void 0,!1)
              ]},void 0,!0),
              s.username&&!PLACEHOLDER_USERNAMES.includes(String(s.username).trim().replace(/^@+/,"").toLowerCase())&&e.jsxDEV("p",{className:"text-[11px] text-muted-foreground truncate",children:["@",s.username]},void 0,!0)
            ]},void 0,!0)
          ]
        },void 0,!0),
        e.jsxDEV(I,{targetUserId:s.user_id,compact:!0,followOnly:!0},void 0,!1)
      ]},s.user_id,!0))},void 0,!1)
    },void 0,!1)
  ]},void 0,!0);
};

export{Z as default};
