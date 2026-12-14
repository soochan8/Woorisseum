// 이전 배포본이 있으면 이 차단 함수로 교체하거나 대시보드에서 삭제한다. 외부 API는 호출하지 않는다.
Deno.serve(() => new Response(JSON.stringify({ error: "FEATURE_REMOVED" }), {
    status: 410, headers: { "Content-Type": "application/json", "Cache-Control": "no-store" },
}));
