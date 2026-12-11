/* ==========================================================================
   nexPrint - 3D Toshiba e-STUDIO MFP Digital Twin (Three.js r128)
   Renders interactive 3D MFP & pins live SNMP errors/warnings onto units.
   ========================================================================== */
(function () {
  'use strict';

  var state = {
    renderer: null,
    scene: null,
    camera: null,
    mfpGroup: null,
    animId: null,
    units: {},
    callouts: [],
    container: null,
    overlay: null,
    rotY: -0.58,
    rotX: 0.24,
    zoom: 5.4,
    dragging: false,
    lastX: 0,
    lastY: 0,
    autoSpin: true
  };

  function dispose() {
    if (state.animId) {
      cancelAnimationFrame(state.animId);
      state.animId = null;
    }
    if (state.renderer) {
      try {
        state.renderer.dispose();
        if (state.renderer.domElement && state.renderer.domElement.parentNode) {
          state.renderer.domElement.parentNode.removeChild(state.renderer.domElement);
        }
      } catch (e) {}
      state.renderer = null;
    }
    if (state.overlay) {
      state.overlay.innerHTML = '';
    }
    state.scene = null;
    state.camera = null;
    state.mfpGroup = null;
    state.units = {};
    state.callouts = [];
  }

  function makeBox(w, h, d, color, opts) {
    opts = opts || {};
    var r = opts.radius !== undefined ? Math.min(opts.radius, w * 0.25, h * 0.25) : 0.035;
    var geo;
    if (r > 0.004 && d > 0.06) {
      var hw = w / 2 - r;
      var hh = h / 2 - r;
      var shape = new THREE.Shape();
      shape.moveTo(-hw, -h / 2);
      shape.lineTo(hw, -h / 2);
      shape.quadraticCurveTo(w / 2, -h / 2, w / 2, -hh);
      shape.lineTo(w / 2, hh);
      shape.quadraticCurveTo(w / 2, h / 2, hw, h / 2);
      shape.lineTo(-hw, h / 2);
      shape.quadraticCurveTo(-w / 2, h / 2, -w / 2, hh);
      shape.lineTo(-w / 2, -hh);
      shape.quadraticCurveTo(-w / 2, -h / 2, -hw, -h / 2);
      var bevel = Math.min(0.018, d * 0.12);
      geo = new THREE.ExtrudeGeometry(shape, {
        depth: Math.max(0.01, d - bevel * 2),
        bevelEnabled: true,
        bevelSegments: 3,
        steps: 1,
        bevelSize: bevel,
        bevelThickness: bevel
      });
      geo.center();
    } else {
      geo = new THREE.BoxGeometry(w, h, d);
    }
    var mat = new THREE.MeshStandardMaterial({
      color: color,
      roughness: opts.roughness !== undefined ? opts.roughness : 0.45,
      metalness: opts.metalness !== undefined ? opts.metalness : 0.12,
      emissive: opts.emissive || 0x000000,
      emissiveIntensity: opts.emissiveIntensity || 0
    });
    var mesh = new THREE.Mesh(geo, mat);
    mesh.castShadow = true;
    mesh.receiveShadow = true;
    return mesh;
  }

  function registerUnit(key, mesh, labelPosLocal) {
    state.units[key] = {
      mesh: mesh,
      baseColor: mesh.material.color.getHex(),
      baseEmissive: mesh.material.emissive.getHex(),
      labelPos: labelPosLocal.clone(),
      severity: null // 'error' | 'warning' | 'printing' | 'ok' | 'offline'
    };
  }

  function buildMfpModel() {
    var group = new THREE.Group();

    // Toshiba e-STUDIO 4518A signature matte-black & gunmetal-silver palette
    var bodyBlack = 0x18181b;
    var bodyPanel = 0x222226;
    var darkObsidian = 0x0f0f12;
    var gunmetal = 0x3f3f46;
    var silverAccent = 0x94a3b8;

    // 1. Matte-black Pedestal base + 4 recessed caster wheels
    var pedestal = makeBox(1.86, 0.16, 1.56, darkObsidian, { roughness: 0.65, metalness: 0.15 });
    pedestal.position.set(0, -1.52, 0);
    group.add(pedestal);

    [[-0.78, -0.62], [0.78, -0.62], [-0.78, 0.62], [0.78, 0.62]].forEach(function (pos) {
      var wheel = new THREE.Mesh(
        new THREE.CylinderGeometry(0.09, 0.09, 0.08, 16),
        new THREE.MeshStandardMaterial({ color: 0x09090b, roughness: 0.75 })
      );
      wheel.rotation.z = Math.PI / 2;
      wheel.position.set(pos[0], -1.66, pos[1]);
      group.add(wheel);
    });

    // 2. 4x Matte-black Paper Drawers (Tray 1 top -> Tray 4 bottom) with gunmetal grip handles
    var trayYs = [-0.46, -0.74, -1.02, -1.30];
    for (var i = 0; i < 4; i++) {
      var trayNum = i + 1;
      var tray = makeBox(1.74, 0.24, 1.48, bodyBlack, { roughness: 0.42, metalness: 0.18 });
      tray.position.set(0, trayYs[i], 0.02);
      group.add(tray);

      var handle = makeBox(0.58, 0.042, 0.055, gunmetal, { roughness: 0.35, metalness: 0.35 });
      handle.position.set(0, trayYs[i] + 0.03, 0.78);
      group.add(handle);

      var paperSlit = makeBox(0.14, 0.025, 0.02, 0x38bdf8, { emissive: 0x0284c7, emissiveIntensity: 0.45 });
      paperSlit.position.set(-0.62, trayYs[i] + 0.04, 0.77);
      group.add(paperSlit);

      registerUnit('TRAY_' + trayNum, tray, new THREE.Vector3(-0.92, trayYs[i], 0.65));
    }

    // 3. Main Engine / Fuser Core (Center chassis) + Toshiba silver/blue trim
    var engine = makeBox(1.82, 0.88, 1.52, bodyBlack, { roughness: 0.4, metalness: 0.18 });
    engine.position.set(0, 0.14, 0);
    group.add(engine);
    registerUnit('ENGINE', engine, new THREE.Vector3(-0.95, 0.18, 0.55));

    var brandTrim = makeBox(1.84, 0.028, 0.03, silverAccent, { roughness: 0.25, metalness: 0.6 });
    brandTrim.position.set(0, 0.57, 0.76);
    group.add(brandTrim);

    // Inner Output Catch Tray cavity (Deep obsidian recess) + crisp white output sheet
    var outputRecess = makeBox(1.02, 0.26, 1.24, darkObsidian, { roughness: 0.7 });
    outputRecess.position.set(-0.22, 0.44, 0.16);
    group.add(outputRecess);
    registerUnit('OUTPUT', outputRecess, new THREE.Vector3(-0.78, 0.46, 0.78));

    var outputSheet = makeBox(0.52, 0.015, 0.68, 0xf8fafc, { roughness: 0.8 });
    outputSheet.position.set(-0.22, 0.33, 0.24);
    outputSheet.rotation.y = 0.04;
    group.add(outputSheet);

    // 4. Front Toner Access Door + Toner Bay (Right front)
    var frontCover = makeBox(0.62, 0.76, 0.07, bodyPanel, { roughness: 0.38, metalness: 0.22 });
    frontCover.position.set(0.56, 0.14, 0.78);
    group.add(frontCover);
    registerUnit('COVER', frontCover, new THREE.Vector3(0.88, 0.26, 0.84));

    var badgeStrip = makeBox(0.24, 0.025, 0.02, silverAccent, { roughness: 0.2, metalness: 0.7 });
    badgeStrip.position.set(0.68, 0.46, 0.82);
    group.add(badgeStrip);

    var tonerBay = makeBox(0.52, 0.32, 0.14, gunmetal, { roughness: 0.4 });
    tonerBay.position.set(0.56, 0.28, 0.72);
    group.add(tonerBay);
    registerUnit('TONER', tonerBay, new THREE.Vector3(0.92, 0.36, 0.76));

    // 5. Waste Toner Box (Lower front-right inside/edge)
    var wasteBox = makeBox(0.46, 0.22, 0.16, 0x27272a, { roughness: 0.5 });
    wasteBox.position.set(0.56, -0.14, 0.74);
    group.add(wasteBox);
    registerUnit('WASTE', wasteBox, new THREE.Vector3(0.92, -0.14, 0.76));

    // 6. Bypass Tray (Right side fold-out)
    var bypass = makeBox(0.52, 0.06, 0.86, bodyPanel, { roughness: 0.42, metalness: 0.2 });
    bypass.position.set(1.14, 0.02, 0);
    bypass.rotation.z = -0.22;
    group.add(bypass);
    registerUnit('BYPASS', bypass, new THREE.Vector3(1.38, 0.06, 0.3));

    // 7. Scanner Glass Base + Top RADF (Black Document Feeder)
    var scannerBase = makeBox(1.84, 0.18, 1.52, darkObsidian, { roughness: 0.45, metalness: 0.2 });
    scannerBase.position.set(0, 0.68, 0);
    group.add(scannerBase);

    var adf = makeBox(1.66, 0.24, 1.38, bodyBlack, { roughness: 0.38, metalness: 0.2 });
    adf.position.set(-0.04, 0.90, -0.02);
    group.add(adf);

    var adfFeeder = makeBox(0.68, 0.06, 0.98, bodyPanel, { roughness: 0.4, metalness: 0.2 });
    adfFeeder.position.set(0.52, 1.04, -0.02);
    adfFeeder.rotation.z = -0.14;
    group.add(adfFeeder);

    var adfAccent = makeBox(0.42, 0.02, 0.98, silverAccent, { roughness: 0.25, metalness: 0.6 });
    adfAccent.position.set(0.24, 1.03, -0.02);
    group.add(adfAccent);
    registerUnit('ADF', adf, new THREE.Vector3(-0.88, 0.96, 0.55));

    // 8. Control Panel 10.1" Tilting Touchscreen (Front-Top Right)
    var panelArm = makeBox(0.14, 0.14, 0.24, darkObsidian);
    panelArm.position.set(0.66, 0.76, 0.84);
    group.add(panelArm);

    var panelBody = makeBox(0.66, 0.38, 0.07, darkObsidian, { roughness: 0.28, metalness: 0.3 });
    panelBody.position.set(0.66, 0.88, 0.96);
    panelBody.rotation.x = -0.58;
    group.add(panelBody);

    var screen = makeBox(0.54, 0.28, 0.02, 0x090d16, { roughness: 0.15, emissive: 0x2563eb, emissiveIntensity: 0.55 });
    screen.position.set(0.66, 0.89, 0.99);
    screen.rotation.x = -0.58;
    group.add(screen);

    var statusLed = makeBox(0.14, 0.03, 0.03, 0x10b981, { emissive: 0x10b981, emissiveIntensity: 0.95 });
    statusLed.position.set(0.84, 0.76, 1.04);
    statusLed.rotation.x = -0.58;
    group.add(statusLed);
    registerUnit('PANEL', statusLed, new THREE.Vector3(0.95, 0.95, 1.02));

    return group;
  }

  function analyzePrinterFaults(p) {
    var callouts = [];
    var unitSev = {};
    var isOffline = (p.status === 'OFFLINE');
    var isPrinting = !isOffline && (p.currentlyPrinting || p.status === 'PRINTING' || p.hrPrinterStatusText === 'PRINTING');

    function addCallout(unitKey, severity, title, detail) {
      if (!state.units[unitKey]) unitKey = 'ENGINE';
      var rank = { error: 3, warning: 2, printing: 1, ok: 0, offline: 1 };
      if (!unitSev[unitKey] || rank[severity] > rank[unitSev[unitKey]]) {
        unitSev[unitKey] = severity;
      }
      var existing = callouts.find(function (c) { return c.unitKey === unitKey; });
      if (existing) {
        if (detail && existing.detail.indexOf(detail) === -1) {
          existing.detail += ' • ' + detail;
        }
        if (rank[severity] > rank[existing.severity]) existing.severity = severity;
      } else {
        callouts.push({ unitKey: unitKey, severity: severity, title: title, detail: detail || '' });
      }
    }

    if (isOffline) {
      addCallout('PANEL', 'offline', 'OFFLINE', 'Unreachable on LAN');
      return { callouts: callouts, unitSev: unitSev, isOffline: true, isPrinting: false };
    }

    // 1. Check Trays
    if (Array.isArray(p.trays)) {
      p.trays.forEach(function (t) {
        if (String(t.status).toUpperCase() === 'EMPTY') {
          var name = String(t.trayName || '');
          var m = name.match(/([1-4])/);
          var key = name.toLowerCase().indexOf('bypass') !== -1 ? 'BYPASS' : ('TRAY_' + (m ? m[1] : '1'));
          addCallout(key, 'error', name + ' Empty', t.paperSize || 'Load paper');
        }
      });
    }

    // 2. Check Toners
    if (Array.isArray(p.toners)) {
      p.toners.forEach(function (tn) {
        var pct = Number(tn.levelPercent);
        if (!isNaN(pct) && pct <= 15) {
          addCallout('TONER', pct <= 5 ? 'error' : 'warning', 'Toner ' + (pct <= 5 ? 'Empty' : 'Low'), (tn.name || 'Toner') + ': ' + pct + '%');
        }
      });
    }

    // 3. Check Waste Toner
    if (p.wasteTonerStatus && p.wasteTonerStatus !== 'OK') {
      addCallout('WASTE', p.wasteTonerStatus === 'FULL' ? 'error' : 'warning', 'Waste Toner ' + p.wasteTonerStatus, 'Replace waste box');
    }

    // 4. Parse RFC 3805 alertDetails + alerts + detectedErrors
    var texts = [];
    if (Array.isArray(p.alertDetails)) {
      p.alertDetails.forEach(function (ad) {
        texts.push({
          sev: (ad.severity === 'CRITICAL' || p.status === 'ERROR') ? 'error' : 'warning',
          title: ad.codeName || ('Alert #' + ad.code),
          text: ((ad.codeName || '') + ' ' + (ad.location || '') + ' ' + (ad.description || '')).trim(),
          desc: ad.description || ad.location || ''
        });
      });
    }
    if (Array.isArray(p.alerts)) {
      p.alerts.forEach(function (a) {
        texts.push({ sev: p.status === 'ERROR' ? 'error' : 'warning', title: 'Alert', text: String(a), desc: String(a) });
      });
    }
    if (Array.isArray(p.detectedErrors)) {
      p.detectedErrors.forEach(function (e) {
        texts.push({ sev: p.status === 'ERROR' ? 'error' : 'warning', title: String(e), text: String(e), desc: String(e) });
      });
    }

    texts.forEach(function (item) {
      var up = item.text.toUpperCase();
      if (up.indexOf('ADF') !== -1 || up.indexOf('FEEDER') !== -1 || up.indexOf('SCANNER') !== -1) {
        addCallout('ADF', item.sev, item.title, item.desc);
      } else if (up.indexOf('BYPASS') !== -1) {
        addCallout('BYPASS', item.sev, item.title, item.desc);
      } else if (up.match(/(?:DRAWER|TRAY|CASSETTE)\s*([1-4])/)) {
        var n = up.match(/(?:DRAWER|TRAY|CASSETTE)\s*([1-4])/)[1];
        addCallout('TRAY_' + n, item.sev, item.title, item.desc);
      } else if (up.indexOf('PAPER') !== -1 || up.indexOf('EMPTY') !== -1) {
        addCallout('TRAY_1', item.sev, item.title, item.desc);
      } else if (up.indexOf('TONER') !== -1 || up.indexOf('CARTRIDGE') !== -1) {
        addCallout('TONER', item.sev, item.title, item.desc);
      } else if (up.indexOf('WASTE') !== -1) {
        addCallout('WASTE', item.sev, item.title, item.desc);
      } else if (up.indexOf('COVER') !== -1 || up.indexOf('DOOR') !== -1) {
        addCallout('COVER', item.sev, item.title, item.desc);
      } else if (up.indexOf('OUTPUT') !== -1 || up.indexOf('FINISHER') !== -1 || up.indexOf('BIN') !== -1) {
        addCallout('OUTPUT', item.sev, item.title, item.desc);
      } else if (up.indexOf('JAM') !== -1 || up.indexOf('MISFEED') !== -1 || up.indexOf('FUSER') !== -1 || up.indexOf('SERVICE') !== -1) {
        addCallout('ENGINE', item.sev, item.title, item.desc);
      } else {
        addCallout('PANEL', item.sev, item.title, item.desc);
      }
    });

    if (callouts.length === 0) {
      if (isPrinting) {
        addCallout('OUTPUT', 'printing', 'PRINTING', 'Active job in progress');
        unitSev.PANEL = 'printing';
      } else {
        addCallout('PANEL', 'ok', 'ALL SYSTEMS NORMAL', 'Ready for print & copy');
        unitSev.PANEL = 'ok';
      }
    }

    return { callouts: callouts, unitSev: unitSev, isOffline: false, isPrinting: isPrinting };
  }

  function createCalloutDom(overlay, callouts) {
    overlay.innerHTML = '';
    callouts.forEach(function (c) {
      var el = document.createElement('div');
      var bg = 'rgba(16, 185, 129, 0.18)';
      var border = 'rgba(16, 185, 129, 0.55)';
      var dot = '#10B981';
      var textCol = '#065F46';
      if (c.severity === 'error') {
        bg = 'rgba(239, 68, 68, 0.20)';
        border = 'rgba(239, 68, 68, 0.60)';
        dot = '#EF4444';
        textCol = '#7F1D1D';
      } else if (c.severity === 'warning') {
        bg = 'rgba(245, 158, 11, 0.22)';
        border = 'rgba(245, 158, 11, 0.65)';
        dot = '#F59E0B';
        textCol = '#78350F';
      } else if (c.severity === 'printing') {
        bg = 'rgba(139, 92, 246, 0.20)';
        border = 'rgba(139, 92, 246, 0.58)';
        dot = '#8B5CF6';
        textCol = '#4C1D95';
      } else if (c.severity === 'offline') {
        bg = 'rgba(100, 116, 139, 0.22)';
        border = 'rgba(100, 116, 139, 0.55)';
        dot = '#64748B';
        textCol = '#1E293B';
      }

      el.style.cssText = 'position:absolute; pointer-events:none; transform:translate(-50%,-50%); background:' + bg + '; backdrop-filter:blur(12px); -webkit-backdrop-filter:blur(12px); color:' + textCol + '; border:1px solid ' + border + '; border-radius:10px; padding:5px 10px; font-size:10.5px; font-weight:800; line-height:1.25; box-shadow:0 8px 24px rgba(15,23,42,0.14), inset 0 1px 0 rgba(255,255,255,0.45); white-space:nowrap; max-width:205px; overflow:hidden; text-overflow:ellipsis; z-index:4; display:flex; align-items:center; gap:7px;';
      el.innerHTML = '<span style="width:8px; height:8px; border-radius:50%; background:' + dot + '; box-shadow:0 0 8px ' + dot + '; flex-shrink:0;"></span>' +
        '<div style="min-width:0; overflow:hidden; text-overflow:ellipsis;">' +
        '<div>' + c.title + '</div>' +
        (c.detail ? '<div style="font-size:9.5px; font-weight:600; opacity:0.85; overflow:hidden; text-overflow:ellipsis;">' + c.detail + '</div>' : '') +
        '</div>';
      overlay.appendChild(el);
      c.dom = el;
    });
  }

  function render(containerId, printerDto) {
    dispose();
    if (typeof THREE === 'undefined') return;

    var wrap = document.getElementById(containerId);
    if (!wrap) return;
    state.container = wrap;

    var canvasHost = wrap.querySelector('.noc-3d-canvas') || wrap;
    var overlay = wrap.querySelector('.noc-3d-overlay');
    if (!overlay) {
      overlay = document.createElement('div');
      overlay.className = 'noc-3d-overlay';
      overlay.style.cssText = 'position:absolute; inset:0; pointer-events:none; overflow:hidden;';
      wrap.appendChild(overlay);
    }
    state.overlay = overlay;

    var w = wrap.clientWidth || 640;
    var h = wrap.clientHeight || 270;

    var scene = new THREE.Scene();
    state.scene = scene;

    var camera = new THREE.PerspectiveCamera(36, w / h, 0.1, 50);
    state.camera = camera;

    var renderer = new THREE.WebGLRenderer({ antialias: true, alpha: true });
    renderer.setClearColor(0x000000, 0);
    renderer.setSize(w, h);
    renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 2));
    canvasHost.innerHTML = '';
    canvasHost.appendChild(renderer.domElement);
    state.renderer = renderer;

    // Studio Lighting + Soft Ground Shadow Disc
    scene.add(new THREE.AmbientLight(0xffffff, 0.78));
    var dirLight = new THREE.DirectionalLight(0xffffff, 0.85);
    dirLight.position.set(4, 7, 5);
    scene.add(dirLight);
    var fillLight = new THREE.DirectionalLight(0x93c5fd, 0.42);
    fillLight.position.set(-4, 2, -4);
    scene.add(fillLight);

    var shadowDisc = new THREE.Mesh(
      new THREE.CircleGeometry(1.55, 32),
      new THREE.MeshBasicMaterial({ color: 0x94a3b8, transparent: true, opacity: 0.22 })
    );
    shadowDisc.rotation.x = -Math.PI / 2;
    shadowDisc.position.y = -1.74;
    scene.add(shadowDisc);

    var mfp = buildMfpModel();
    scene.add(mfp);
    state.mfpGroup = mfp;

    var diag = analyzePrinterFaults(printerDto);
    state.callouts = diag.callouts;
    createCalloutDom(overlay, state.callouts);

    Object.keys(diag.unitSev).forEach(function (k) {
      if (state.units[k]) state.units[k].severity = diag.unitSev[k];
    });

    // If front cover error, tilt cover open slightly
    if (diag.unitSev.COVER === 'error' && state.units.COVER) {
      state.units.COVER.mesh.position.z = 0.88;
      state.units.COVER.mesh.rotation.y = 0.25;
    }

    // Orbit drag + zoom handlers
    state.rotY = -0.58;
    state.rotX = 0.24;
    state.zoom = 5.4;
    state.autoSpin = true;

    var domEl = renderer.domElement;
    domEl.style.cursor = 'grab';
    domEl.onpointerdown = function (e) {
      state.dragging = true;
      state.autoSpin = false;
      state.lastX = e.clientX;
      state.lastY = e.clientY;
      domEl.style.cursor = 'grabbing';
    };
    window.addEventListener('pointerup', function () {
      state.dragging = false;
      if (domEl) domEl.style.cursor = 'grab';
    });
    domEl.onpointermove = function (e) {
      if (!state.dragging) return;
      state.rotY += (e.clientX - state.lastX) * 0.01;
      state.rotX = Math.max(-0.3, Math.min(0.95, state.rotX + (e.clientY - state.lastY) * 0.008));
      state.lastX = e.clientX;
      state.lastY = e.clientY;
    };
    domEl.onwheel = function (e) {
      e.preventDefault();
      state.zoom = Math.max(3.4, Math.min(8.5, state.zoom + (e.deltaY > 0 ? 0.35 : -0.35)));
    };

    var t0 = Date.now();
    function animate() {
      if (!state.renderer || !state.scene || !state.camera) return;
      state.animId = requestAnimationFrame(animate);

      var elapsed = (Date.now() - t0) * 0.001;
      if (state.autoSpin && !state.dragging) {
        state.rotY = -0.58 + Math.sin(elapsed * 0.45) * 0.28;
      }

      camera.position.x = Math.sin(state.rotY) * Math.cos(state.rotX) * state.zoom;
      camera.position.y = Math.sin(state.rotX) * state.zoom - 0.1;
      camera.position.z = Math.cos(state.rotY) * Math.cos(state.rotX) * state.zoom;
      camera.lookAt(0, -0.22, 0);

      // Pulse highlighted faulty/warning units
      var pulse = 0.5 + 0.5 * Math.sin(elapsed * 5.2);
      Object.keys(state.units).forEach(function (k) {
        var u = state.units[k];
        if (!u.severity) return;
        var mat = u.mesh.material;
        if (u.severity === 'error') {
          mat.emissive.setHex(0xef4444);
          mat.emissiveIntensity = 0.35 + pulse * 0.55;
        } else if (u.severity === 'warning') {
          mat.emissive.setHex(0xf59e0b);
          mat.emissiveIntensity = 0.3 + pulse * 0.45;
        } else if (u.severity === 'printing') {
          mat.emissive.setHex(0x8b5cf6);
          mat.emissiveIntensity = 0.35 + pulse * 0.45;
        } else if (u.severity === 'offline') {
          mat.emissive.setHex(0x64748b);
          mat.emissiveIntensity = 0.2;
        } else if (u.severity === 'ok') {
          mat.emissive.setHex(0x10b981);
          mat.emissiveIntensity = 0.8;
        }
      });

      renderer.render(scene, camera);

      // Project 3D unit anchors to 2D callout badges (keep below top toolbar & de-overlap)
      var cw = wrap.clientWidth || w;
      var ch = wrap.clientHeight || h;
      var placed = [];
      state.callouts.forEach(function (c) {
        var u = state.units[c.unitKey];
        if (!u || !c.dom) return;
        var v = u.labelPos.clone();
        v.project(camera);
        var sx = (v.x * 0.5 + 0.5) * cw;
        var sy = (-v.y * 0.5 + 0.5) * ch;
        // Nudge badges outward to the sides so they don't cover the MFP body
        sx += (sx < cw * 0.5) ? -34 : 34;
        sx = Math.max(95, Math.min(cw - 95, sx));
        sy = Math.max(54, Math.min(ch - 26, sy));
        for (var k = 0; k < placed.length; k++) {
          if (Math.abs(placed[k].x - sx) < 160 && Math.abs(placed[k].y - sy) < 38) {
            sy = Math.min(ch - 26, placed[k].y + 40);
          }
        }
        placed.push({ x: sx, y: sy });
        c.dom.style.left = sx + 'px';
        c.dom.style.top = sy + 'px';
      });
    }
    animate();
  }

  function resetView() {
    state.rotY = -0.58;
    state.rotX = 0.24;
    state.zoom = 5.4;
    state.autoSpin = true;
  }

  window.NocPrinter3D = {
    render: render,
    dispose: dispose,
    resetView: resetView
  };
})();
