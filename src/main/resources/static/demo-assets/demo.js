(() => {
  "use strict";

  const DEMO_POINT = { lat: 64.1466, lng: -21.9426 };
  const actors = { CUSTOMER: [], RESTAURANT: [], RIDER: [], ADMIN: [] };
  const exchanges = new Map();
  const state = {
    activeTab: "login",
    lastOrder: null,
    lastOrderRequest: null,
    lastPayment: null,
    pingTimer: null,
    offerTimer: null,
    pingController: null,
    offerController: null,
    trackingController: null
  };
  const $ = (id) => document.getElementById(id);

  $("api-origin").textContent = window.location.origin;

  function renderSession() {
    const count = ["CUSTOMER", "RESTAURANT", "RIDER"].filter((role) => actors[role].length).length;
    const order = state.lastOrder;
    $("session-actors").textContent = count ? `${count} of 3 roles ready` : "None yet";
    $("session-order").textContent = order ? `${order.id.slice(0, 8)}, ${order.status}` : "None yet";
    $("session-payment").textContent = order && state.paidOrderId === order.id ? "Accepted by API" : "Not sent";
  }

  function noteOrder(order) {
    state.lastOrder = order;
    renderSession();
  }

  // aria-busy instead of disabled, so the button keeps keyboard focus.
  function onAction(id, action) {
    const button = $(id);
    button.addEventListener("click", async () => {
      if (button.getAttribute("aria-busy") === "true") return;
      button.setAttribute("aria-busy", "true");
      try {
        await action();
      } finally {
        button.removeAttribute("aria-busy");
      }
    });
  }

  function pretty(value) {
    if (typeof value === "string") return value;
    return JSON.stringify(value, null, 2);
  }

  function scrub(value, key = "") {
    if (/token|password|secret|signature/i.test(key)) return "[hidden]";
    if (Array.isArray(value)) return value.map((entry) => scrub(entry));
    if (value && typeof value === "object") {
      return Object.fromEntries(Object.entries(value).map(([childKey, childValue]) => {
        if (/authorization/i.test(childKey)) return [childKey, "[Bearer token hidden]"];
        if (/x-signature/i.test(childKey)) return [childKey, signatureForDisplay(childValue)];
        return [childKey, scrub(childValue, childKey)];
      }));
    }
    return value;
  }

  function signatureForDisplay(value) {
    if (typeof value !== "string") return "[signature hidden]";
    const timestamp = value.match(/(?:^|,)\s*t=(\d+)/);
    return `${timestamp ? `t=${timestamp[1]},` : ""}v1=[hidden]`;
  }

  function writeExchange(target, request, response, status, append = false) {
    const current = exchanges.get(target) || [];
    const item = {
      request: pretty(scrub(request)),
      response: pretty(scrub(response)),
      status: String(status)
    };
    const entries = append ? current.concat(item) : [item];
    exchanges.set(target, entries.slice(-4));
    const visible = exchanges.get(target);
    $(`${target}-request`).textContent = visible.map((entry) => entry.request).join("\n\n---\n\n");
    $(`${target}-response`).textContent = visible.map((entry) => entry.response).join("\n\n---\n\n");
    const code = $(`${target}-code`);
    code.textContent = visible.map((entry) => entry.status).join(" / ");
    code.classList.toggle("success", visible.every((entry) => /^2/.test(entry.status)));
    code.classList.toggle("error", visible.some((entry) => !/^2/.test(entry.status)));
  }

  function setLocalError(target, message) {
    writeExchange(target, { error: message }, { error: message }, "INPUT");
  }

  function displayHeaders(headers) {
    const visible = {};
    Object.entries(headers || {}).forEach(([key, value]) => {
      if (/authorization/i.test(key)) visible[key] = "[Bearer token hidden]";
      else if (/x-signature/i.test(key)) visible[key] = signatureForDisplay(value);
      else visible[key] = value;
    });
    return visible;
  }

  async function apiCall(target, path, options = {}) {
    const method = options.method || "GET";
    const headers = { ...(options.headers || {}) };
    let body;
    if (options.rawBody !== undefined) {
      body = options.rawBody;
    } else if (options.body !== undefined) {
      body = JSON.stringify(options.body);
      headers["Content-Type"] = "application/json";
    }
    const shownRequest = {
      method,
      path,
      headers: displayHeaders(headers),
      ...(options.displayBody !== undefined ? { body: options.displayBody } :
        options.body !== undefined ? { body: options.body } : {})
    };
    if (!options.append) {
      const code = $(`${target}-code`);
      code.textContent = "Sending…";
      code.classList.remove("success", "error");
    }
    try {
      const response = await fetch(path, { method, headers, body, signal: options.signal });
      const text = await response.text();
      let data = text;
      if (text) {
        try {
          data = JSON.parse(text);
        } catch {
          data = text;
        }
      }
      writeExchange(target, shownRequest, data || "(empty response)", response.status, options.append);
      return { ok: response.ok, status: response.status, data };
    } catch (error) {
      if (options.signal && options.signal.aborted) {
        if (!options.append) $(`${target}-code`).textContent = "Stopped";
        return { ok: false, status: "ABORTED", data: null };
      }
      const message = error instanceof Error ? error.message : "Network request failed";
      writeExchange(target, shownRequest, { error: message }, "NETWORK", options.append);
      return { ok: false, status: "NETWORK", data: null };
    }
  }

  function authHeaders(actor) {
    return { Authorization: `Bearer ${actor.token}` };
  }

  function addActor(role, id, token, source) {
    if (!role || !id || !token || !actors[role]) return null;
    const existing = actors[role].find((actor) => actor.id === id);
    if (existing) {
      existing.token = token;
      existing.source = source;
      return existing;
    }
    const actor = { role, id, token, source };
    actors[role].push(actor);
    refreshActorSelectors();
    return actor;
  }

  function refreshActorSelectors() {
    document.querySelectorAll("select[data-actor-role]").forEach((select) => {
      const role = select.dataset.actorRole;
      const previous = select.value;
      select.replaceChildren();
      const placeholder = document.createElement("option");
      placeholder.value = "";
      placeholder.textContent = actors[role].length ? "Choose an actor" : "Create actors or log in first";
      select.append(placeholder);
      actors[role].forEach((actor) => {
        const option = document.createElement("option");
        option.value = actor.id;
        option.textContent = `${actor.id.slice(0, 8)} · ${actor.source}`;
        select.append(option);
      });
      if (actors[role].some((actor) => actor.id === previous)) select.value = previous;
      else if (actors[role].length === 1) select.value = actors[role][0].id;
    });
    renderSession();
  }

  function selectedActor(selectId, role, target) {
    const id = $(selectId).value;
    const actor = actors[role].find((candidate) => candidate.id === id);
    if (!actor) setLocalError(target, `Select a ${role.toLowerCase()} actor first.`);
    return actor || null;
  }

  function updateOrderFields(order) {
    if (!order || !order.id) return;
    ["payment-order-id", "restaurant-order-id", "dispatch-order-id", "tracking-order-id", "support-order-id"]
      .forEach((id) => { $(id).value = order.id; });
    if (order.total !== undefined && order.total !== null) $("payment-amount").value = Number(order.total).toFixed(2);
  }

  async function createDemoActors() {
    const body = {
      riders: 1,
      restaurants: 1,
      customers: 1,
      near: DEMO_POINT,
      rider_capacity: 2
    };
    const result = await apiCall("login-demo", "/api/eval/actors", {
      method: "POST",
      body,
      headers: { "Content-Type": "application/json" }
    });
    if (!result.ok || !result.data) return;
    result.data.riders.forEach((actor) => addActor("RIDER", actor.id, actor.token, "eval"));
    result.data.restaurants.forEach((actor) => addActor("RESTAURANT", actor.id, actor.token, "eval"));
    result.data.customers.forEach((actor) => addActor("CUSTOMER", actor.id, actor.token, "eval"));
    $("drop-lat").value = DEMO_POINT.lat;
    $("drop-lng").value = DEMO_POINT.lng;
    $("rider-lat").value = DEMO_POINT.lat;
    $("rider-lng").value = DEMO_POINT.lng;
    $("register-lat").value = DEMO_POINT.lat;
    $("register-lng").value = DEMO_POINT.lng;
    const customer = result.data.customers[0];
    const restaurant = result.data.restaurants[0];
    const rider = result.data.riders[0];
    if (customer) $("order-customer").value = customer.id;
    if (restaurant) $("order-restaurant").value = restaurant.id;
    if (rider) {
      $("location-rider").value = rider.id;
      $("dispatch-rider").value = rider.id;
    }
    if (customer) {
      $("tracking-customer").value = customer.id;
      $("support-customer").value = customer.id;
    }
    if (restaurant) $("restaurant-actor").value = restaurant.id;
  }

  async function registerAccount(event) {
    event.preventDefault();
    const role = $("register-role").value;
    const body = {
      name: $("register-name").value.trim(),
      email: $("register-email").value.trim(),
      password: $("register-password").value,
      role,
      lat: Number($("register-lat").value),
      lng: Number($("register-lng").value)
    };
    if (role === "RIDER") body.capacity = 2;
    if (role === "RESTAURANT") body.prep_minutes = 15;
    const result = await apiCall("register", "/api/auth/register", {
      method: "POST",
      body,
      headers: { "Content-Type": "application/json" }
    });
    $("register-password").value = "";
    if (result.ok && result.data) addActor(result.data.role, result.data.id, result.data.token, "registered");
  }

  async function loginAccount(event) {
    event.preventDefault();
    const body = { email: $("login-email").value.trim(), password: $("login-password").value };
    const result = await apiCall("login", "/api/auth/login", {
      method: "POST",
      body,
      headers: { "Content-Type": "application/json" }
    });
    $("login-password").value = "";
    if (!result.ok || !result.data) return;
    const actor = addActor(result.data.role, result.data.id, result.data.token, "login");
    const me = await apiCall("login", "/api/auth/me", {
      headers: authHeaders(actor),
      append: true
    });
    if (me.ok && me.data && me.data.role === "ADMIN") {
      $("login-response").textContent += "\n\nAdmin is authenticated. Admin credentials are never included in this page.";
    }
  }

  function currentOrderId(inputId) {
    const entered = $(inputId).value.trim();
    return entered || (state.lastOrder && state.lastOrder.id) || "";
  }

  async function placeOrder(retry) {
    const customer = selectedActor("order-customer", "CUSTOMER", "order");
    const restaurant = selectedActor("order-restaurant", "RESTAURANT", "order");
    if (!customer || !restaurant) return;
    let request = state.lastOrderRequest;
    if (!retry || !request) {
      request = {
        key: crypto.randomUUID(),
        body: {
          restaurant_id: restaurant.id,
          items: [{
            name: $("item-name").value.trim(),
            quantity: Number($("item-quantity").value),
            price: Number($("item-price").value)
          }],
          drop: { lat: Number($("drop-lat").value), lng: Number($("drop-lng").value) }
        },
        actor: customer
      };
      state.lastOrderRequest = request;
      $("repeat-order").disabled = false;
    }
    const result = await apiCall("order", "/api/orders", {
      method: "POST",
      headers: { ...authHeaders(request.actor), "Idempotency-Key": request.key },
      body: request.body
    });
    if (result.ok && result.data) {
      noteOrder(result.data);
      updateOrderFields(result.data);
    }
  }

  async function cancelOrder() {
    const customer = selectedActor("order-customer", "CUSTOMER", "order");
    const id = currentOrderId("restaurant-order-id") || currentOrderId("payment-order-id");
    if (!customer || !id) return setLocalError("order", "Create or enter an order ID first.");
    const result = await apiCall("order", `/api/orders/${encodeURIComponent(id)}/status`, {
      method: "POST",
      headers: authHeaders(customer),
      body: { status: "CANCELLED" }
    });
    if (result.ok) noteOrder(result.data);
  }

  async function changeRestaurantStatus(status) {
    const restaurant = selectedActor("restaurant-actor", "RESTAURANT", "restaurant");
    const id = currentOrderId("restaurant-order-id");
    if (!restaurant || !id) return setLocalError("restaurant", "Select a restaurant and enter an order ID.");
    if (status === "READY" &&
        !window.confirm(`Mark order ${id} READY on ${window.location.host}?\n\nThis queues real dispatch and may offer the order to any eligible online rider. Continue only on staging.`)) {
      return;
    }
    const result = await apiCall("restaurant", `/api/orders/${encodeURIComponent(id)}/status`, {
      method: "POST",
      headers: authHeaders(restaurant),
      body: { status }
    });
    if (result.ok) noteOrder(result.data);
  }

  async function sendLocationPing(isFirst = false) {
    const rider = selectedActor("location-rider", "RIDER", "location");
    if (!rider) return { ok: false };
    if (state.pingController) return { ok: false, status: "IN_PROGRESS" };
    if (!isFirst && $("move-rider").checked) {
      $("rider-lat").value = (Number($("rider-lat").value) + 0.00008).toFixed(6);
      $("rider-lng").value = (Number($("rider-lng").value) + 0.00008).toFixed(6);
    }
    const lat = Number($("rider-lat").value);
    const lng = Number($("rider-lng").value);
    const controller = new AbortController();
    state.pingController = controller;
    try {
      return await apiCall("location", `/api/riders/${encodeURIComponent(rider.id)}/location`, {
        method: "POST",
        headers: authHeaders(rider),
        body: { lat, lng },
        signal: controller.signal
      });
    } finally {
      if (state.pingController === controller) state.pingController = null;
    }
  }

  async function startPings() {
    if (state.activeTab !== "location" || document.visibilityState !== "visible") return;
    stopPings("Pings stopped.");
    const result = await sendLocationPing(true);
    if (!result.ok || state.activeTab !== "location" || document.visibilityState !== "visible") return;
    state.pingTimer = window.setInterval(() => {
      if (state.activeTab !== "location" || document.visibilityState !== "visible") {
        stopPings("Pings paused because this tab is not visible.");
        return;
      }
      void sendLocationPing();
    }, 5000);
    $("start-pings").disabled = true;
    $("stop-pings").disabled = false;
    $("ping-status").textContent = "Sending rider location every 5 seconds.";
  }

  function stopPings(message = "Pings stopped.") {
    if (state.pingTimer !== null) window.clearInterval(state.pingTimer);
    state.pingTimer = null;
    if (state.pingController) state.pingController.abort();
    state.pingController = null;
    $("start-pings").disabled = false;
    $("stop-pings").disabled = true;
    $("ping-status").textContent = message;
  }

  async function refreshOffers() {
    const rider = selectedActor("dispatch-rider", "RIDER", "dispatch");
    if (!rider) return null;
    if (state.offerController) return null;
    const controller = new AbortController();
    state.offerController = controller;
    try {
      return await apiCall("dispatch", `/api/riders/${encodeURIComponent(rider.id)}/offers`, {
        headers: authHeaders(rider),
        signal: controller.signal
      });
    } finally {
      if (state.offerController === controller) state.offerController = null;
    }
  }

  function renderOffers(result) {
    const container = $("offers-list");
    const signature = JSON.stringify([$("dispatch-rider").value, result && result.ok, result && result.data && result.data.offers]);
    if (container.dataset.shown === signature) return;
    container.dataset.shown = signature;
    container.replaceChildren();
    if (!result || !result.ok || !result.data || !Array.isArray(result.data.offers) || result.data.offers.length === 0) {
      const empty = document.createElement("p");
      empty.className = "empty-state";
      empty.textContent = result && result.ok ? "No open offers for this rider." : "Offers could not be loaded.";
      container.append(empty);
      return;
    }
    result.data.offers.forEach((offer) => {
      const row = document.createElement("div");
      row.className = "offer-item";
      const info = document.createElement("div");
      const orderId = document.createElement("code");
      orderId.textContent = `Order ${offer.order_id}`;
      const offerId = document.createElement("code");
      offerId.textContent = `Offer ${offer.offer_id}`;
      info.append(orderId, offerId);
      const actions = document.createElement("div");
      actions.className = "offer-actions";
      [["Accept", "accept"], ["Reject", "reject"]].forEach(([label, action]) => {
        const button = document.createElement("button");
        button.type = "button";
        button.className = `button ${action === "accept" ? "button-primary" : "button-quiet"}`;
        button.textContent = label;
        button.addEventListener("click", () => { void handleOffer(action, offer); });
        actions.append(button);
      });
      row.append(info, actions);
      container.append(row);
    });
  }

  async function handleOffer(action, offer) {
    const rider = selectedActor("dispatch-rider", "RIDER", "dispatch");
    if (!rider) return;
    const result = await apiCall("dispatch", `/api/riders/${encodeURIComponent(rider.id)}/offers/${encodeURIComponent(offer.offer_id)}/${action}`, {
      method: "POST",
      headers: authHeaders(rider),
      body: {}
    });
    if (result.ok) {
      $("dispatch-order-id").value = offer.order_id;
      if (action === "accept") {
        $("tracking-order-id").value = offer.order_id;
        $("restaurant-order-id").value = offer.order_id;
      }
      const refreshed = await refreshOffers();
      renderOffers(refreshed);
    }
  }

  async function startOfferPolling() {
    if (state.activeTab !== "dispatch" || document.visibilityState !== "visible") return;
    stopOfferPolling("Offer polling stopped.");
    const result = await refreshOffers();
    renderOffers(result);
    if (!result || !result.ok || state.activeTab !== "dispatch" || document.visibilityState !== "visible") return;
    state.offerTimer = window.setInterval(async () => {
      if (state.activeTab !== "dispatch" || document.visibilityState !== "visible") {
        stopOfferPolling("Offer polling paused because this tab is not visible.");
        return;
      }
      renderOffers(await refreshOffers());
    }, 4000);
    $("start-offer-poll").disabled = true;
    $("stop-offer-poll").disabled = false;
    $("offer-status").textContent = "Checking offers every 4 seconds.";
  }

  function stopOfferPolling(message = "Offer polling stopped.") {
    if (state.offerTimer !== null) window.clearInterval(state.offerTimer);
    state.offerTimer = null;
    if (state.offerController) state.offerController.abort();
    state.offerController = null;
    $("start-offer-poll").disabled = false;
    $("stop-offer-poll").disabled = true;
    $("offer-status").textContent = message;
  }

  async function riderOrderStatus(status) {
    const rider = selectedActor("dispatch-rider", "RIDER", "dispatch");
    const id = currentOrderId("dispatch-order-id");
    if (!rider || !id) return setLocalError("dispatch", "Select a rider and enter an order ID.");
    const result = await apiCall("dispatch", `/api/orders/${encodeURIComponent(id)}/status`, {
      method: "POST",
      headers: authHeaders(rider),
      body: { status }
    });
    if (result.ok) noteOrder(result.data);
  }

  function addTrackingEvent(eventName, data) {
    const output = $("tracking-response");
    const old = output.textContent === "No response yet." ? [] : output.textContent.split("\n");
    const lines = [`${new Date().toLocaleTimeString()}  ${eventName}`, pretty(scrub(data))];
    output.textContent = old.concat(lines).slice(-80).join("\n");
    output.scrollTop = output.scrollHeight;
  }

  async function startTracking() {
    if (state.activeTab !== "tracking" || document.visibilityState !== "visible") return;
    stopTracking("Not connected.");
    const customer = selectedActor("tracking-customer", "CUSTOMER", "tracking");
    const id = currentOrderId("tracking-order-id");
    if (!customer || !id) return setLocalError("tracking", "Select a customer and enter an order ID.");
    const controller = new AbortController();
    state.trackingController = controller;
    const shownRequest = {
      method: "GET",
      path: `/api/orders/${id}/track`,
      headers: { Authorization: "[Bearer token hidden]", Accept: "text/event-stream" }
    };
    writeExchange("tracking", shownRequest, "Connecting...", "PENDING");
    $("start-tracking").disabled = true;
    $("stop-tracking").disabled = false;
    $("tracking-status").textContent = "Connecting to event stream.";
    try {
      const response = await fetch(`/api/orders/${encodeURIComponent(id)}/track`, {
        headers: { ...authHeaders(customer), Accept: "text/event-stream" },
        signal: controller.signal
      });
      if (!response.ok || !response.body) {
        const text = await response.text();
        let data = text;
        try { data = JSON.parse(text); } catch { /* Keep the response text. */ }
        writeExchange("tracking", shownRequest, data, response.status);
        $("tracking-status").textContent = `Stream request failed (${response.status}).`;
        return;
      }
      writeExchange("tracking", shownRequest, "Connected; waiting for events.", response.status);
      $("tracking-status").textContent = "Connected. Updates arrive when order data changes.";
      const reader = response.body.getReader();
      const decoder = new TextDecoder();
      let buffer = "";
      while (!controller.signal.aborted) {
        const chunk = await reader.read();
        if (chunk.done) break;
        buffer += decoder.decode(chunk.value, { stream: true }).replace(/\r\n/g, "\n");
        let boundary = buffer.indexOf("\n\n");
        while (boundary >= 0) {
          const block = buffer.slice(0, boundary);
          buffer = buffer.slice(boundary + 2);
          parseSseBlock(block);
          boundary = buffer.indexOf("\n\n");
        }
      }
      if (!controller.signal.aborted) $("tracking-status").textContent = "The server closed the stream.";
    } catch (error) {
      if (!controller.signal.aborted) {
        const message = error instanceof Error ? error.message : "Stream request failed";
        writeExchange("tracking", shownRequest, { error: message }, "NETWORK");
        $("tracking-status").textContent = "Stream connection failed.";
      }
    } finally {
      if (state.trackingController === controller) {
        state.trackingController = null;
        $("start-tracking").disabled = false;
        $("stop-tracking").disabled = true;
      }
    }
  }

  function parseSseBlock(block) {
    let eventName = "message";
    const dataLines = [];
    block.split("\n").forEach((line) => {
      if (line.startsWith(":")) return;
      const separator = line.indexOf(":");
      const field = separator < 0 ? line : line.slice(0, separator);
      const value = separator < 0 ? "" : line.slice(separator + 1).replace(/^ /, "");
      if (field === "event") eventName = value;
      if (field === "data") dataLines.push(value);
    });
    if (!dataLines.length) return;
    const raw = dataLines.join("\n");
    let data = raw;
    try { data = JSON.parse(raw); } catch { /* Display non-JSON event data as text. */ }
    addTrackingEvent(eventName, data);
    if (data && data.status && state.lastOrder && data.order_id === state.lastOrder.id) {
      noteOrder({ ...state.lastOrder, status: data.status });
    }
  }

  function stopTracking(message = "Disconnected.") {
    if (state.trackingController) state.trackingController.abort();
    state.trackingController = null;
    $("start-tracking").disabled = false;
    $("stop-tracking").disabled = true;
    $("tracking-status").textContent = message;
  }

  async function signPayment(isReplay) {
    const orderId = currentOrderId("payment-order-id");
    const secretInput = $("webhook-secret");
    const secret = secretInput.value;
    if (!orderId) return setLocalError("payment", "Enter an order ID.");
    if (!secret) return setLocalError("payment", "Enter the webhook secret to sign locally.");
    let payment;
    if (isReplay) {
      if (!state.lastPayment) return setLocalError("payment", "Send a payment event before replaying it.");
      payment = state.lastPayment;
    } else {
      const amount = Number($("payment-amount").value);
      if (!Number.isFinite(amount) || amount <= 0) return setLocalError("payment", "Enter a positive order total.");
      payment = {
        id: `evt_${crypto.randomUUID()}`,
        type: "payment.succeeded",
        data: { order_id: orderId, amount }
      };
      state.lastPayment = payment;
      $("replay-payment").disabled = false;
    }
    const rawBody = JSON.stringify(payment);
    const timestamp = String(Math.floor(Date.now() / 1000));
    const encoder = new TextEncoder();
    try {
      const key = await crypto.subtle.importKey(
        "raw",
        encoder.encode(secret),
        { name: "HMAC", hash: "SHA-256" },
        false,
        ["sign"]
      );
      const signatureBytes = new Uint8Array(await crypto.subtle.sign(
        "HMAC",
        key,
        encoder.encode(`${timestamp}.${rawBody}`)
      ));
      const signature = Array.from(signatureBytes, (byte) => byte.toString(16).padStart(2, "0")).join("");
      secretInput.value = "";
      const result = await apiCall("payment", "/api/payments/webhook", {
        method: "POST",
        headers: { "Content-Type": "application/json", "X-Signature": `t=${timestamp},v1=${signature}` },
        rawBody,
        displayBody: payment
      });
      if (result.ok) {
        state.paidOrderId = payment.data.order_id;
        renderSession();
      }
    } catch (error) {
      secretInput.value = "";
      const detail = error instanceof Error ? error.message : "Browser cryptography is unavailable.";
      setLocalError("payment", `Could not sign in this browser: ${detail}`);
    }
  }

  async function askSupport() {
    const customer = selectedActor("support-customer", "CUSTOMER", "support");
    if (!customer) return;
    const orderId = $("support-order-id").value.trim();
    const body = {
      question: $("support-question").value.trim(),
      ...(orderId ? { order_id: orderId } : {})
    };
    if (!body.question) return setLocalError("support", "Enter a question.");
    await apiCall("support", "/api/support/ask", {
      method: "POST",
      headers: { ...authHeaders(customer), "Content-Type": "application/json" },
      body
    });
  }

  function switchTab(name) {
    state.activeTab = name;
    document.querySelectorAll("[data-tab]").forEach((button) => {
      const active = button.dataset.tab === name;
      button.classList.toggle("active", active);
      button.setAttribute("aria-selected", String(active));
      button.tabIndex = active ? 0 : -1;
      if (active) button.scrollIntoView({ block: "nearest", inline: "nearest" });
    });
    document.querySelectorAll("[data-panel]").forEach((panel) => {
      const active = panel.dataset.panel === name;
      panel.hidden = !active;
      panel.classList.toggle("active", active);
    });
    if (name !== "location") stopPings("Pings stopped because you left the Rider location tab.");
    if (name !== "dispatch") stopOfferPolling("Offer polling stopped because you left the Dispatch tab.");
    if (name !== "tracking") stopTracking("Disconnected because you left the Live tracking tab.");
  }

  function pauseBackgroundWork() {
    if (document.visibilityState === "hidden") {
      stopPings("Pings stopped because the page is hidden.");
      stopOfferPolling("Offer polling stopped because the page is hidden.");
      stopTracking("Disconnected because the page is hidden.");
    }
  }

  const tabs = Array.from(document.querySelectorAll("[data-tab]"));
  tabs.forEach((button, index) => {
    button.tabIndex = index === 0 ? 0 : -1;
    button.addEventListener("click", () => switchTab(button.dataset.tab));
    button.addEventListener("keydown", (event) => {
      const target = {
        ArrowRight: (index + 1) % tabs.length,
        ArrowLeft: (index + tabs.length - 1) % tabs.length,
        Home: 0,
        End: tabs.length - 1
      }[event.key];
      if (target === undefined) return;
      event.preventDefault();
      tabs[target].focus();
      switchTab(tabs[target].dataset.tab);
    });
  });
  document.querySelectorAll("[data-panel]").forEach((panel, index) => {
    const next = tabs[index + 1];
    if (!next) return;
    const button = document.createElement("button");
    button.type = "button";
    button.className = "button next-step";
    button.textContent = `Next: ${next.lastChild.textContent.trim()}`;
    button.addEventListener("click", () => {
      switchTab(next.dataset.tab);
      next.focus();
    });
    panel.append(button);
  });
  onAction("create-demo-actors", createDemoActors);
  $("register-form").addEventListener("submit", (event) => { void registerAccount(event); });
  $("login-form").addEventListener("submit", (event) => { void loginAccount(event); });
  onAction("place-order", () => placeOrder(false));
  onAction("repeat-order", () => placeOrder(true));
  onAction("cancel-order", () => cancelOrder());
  onAction("send-payment", () => signPayment(false));
  onAction("replay-payment", () => signPayment(true));
  onAction("accept-order", () => changeRestaurantStatus("ACCEPTED"));
  onAction("ready-order", () => changeRestaurantStatus("READY"));
  $("start-pings").addEventListener("click", () => { void startPings(); });
  $("stop-pings").addEventListener("click", () => stopPings());
  $("refresh-offers").addEventListener("click", async () => renderOffers(await refreshOffers()));
  $("start-offer-poll").addEventListener("click", () => { void startOfferPolling(); });
  $("stop-offer-poll").addEventListener("click", () => stopOfferPolling());
  onAction("picked-up-order", () => riderOrderStatus("PICKED_UP"));
  onAction("delivered-order", () => riderOrderStatus("DELIVERED"));
  $("start-tracking").addEventListener("click", () => { void startTracking(); });
  $("stop-tracking").addEventListener("click", () => stopTracking());
  onAction("ask-support", () => askSupport());
  $("clear-session").addEventListener("click", () => {
    stopPings();
    stopOfferPolling();
    stopTracking();
    Object.keys(actors).forEach((role) => { actors[role] = []; });
    refreshActorSelectors();
    state.lastOrder = null;
    state.lastOrderRequest = null;
    state.lastPayment = null;
    state.paidOrderId = null;
    delete $("offers-list").dataset.shown;
    $("offers-list").innerHTML = '<p class="empty-state">No offers loaded yet.</p>';
    renderSession();
    $("repeat-order").disabled = true;
    $("replay-payment").disabled = true;
    $("login-password").value = "";
    $("register-password").value = "";
    $("webhook-secret").value = "";
    exchanges.clear();
    document.querySelectorAll(".exchange pre").forEach((output) => {
      output.textContent = output.id.endsWith("-request") ? "Waiting for an action." : "No response yet.";
    });
    document.querySelectorAll(".response-code").forEach((code) => {
      code.textContent = "—";
      code.classList.remove("success", "error");
    });
  });
  document.addEventListener("visibilitychange", pauseBackgroundWork);
  window.addEventListener("pagehide", () => {
    stopPings();
    stopOfferPolling();
    stopTracking();
  });

  refreshActorSelectors();
})();
