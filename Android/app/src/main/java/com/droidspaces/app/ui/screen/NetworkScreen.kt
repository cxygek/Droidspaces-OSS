package com.droidspaces.app.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.annotation.StringRes
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import com.droidspaces.app.R
import com.droidspaces.app.ui.component.DialogFooterRow
import com.droidspaces.app.ui.component.ErrorState
import com.droidspaces.app.ui.component.KernelUnsupportedState
import com.droidspaces.app.ui.component.RootUnavailableState
import com.droidspaces.app.ui.component.DsDialog
import com.droidspaces.app.ui.component.DsDropdown
import com.droidspaces.app.ui.component.DsTextFieldDefaults
import com.droidspaces.app.util.ForwardState
import com.droidspaces.app.util.StaticLeaseConfig
import com.droidspaces.app.util.HostNetworkManager.ReturnRouteState
import com.droidspaces.app.util.IconUtils
import com.droidspaces.app.util.ForwardStatus
import com.droidspaces.app.util.HostForward
import com.droidspaces.app.util.HostLanStatus
import com.droidspaces.app.util.HostNetworkManager
import com.droidspaces.app.util.LanBridge
import com.droidspaces.app.util.RunningContainer
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How long to keep asking for a lease before telling the user it is late. */
private const val LEASE_POLLS = 40
private const val LEASE_POLL_MS = 300L

/**
 * The phone's own side of the container network: the LAN it is plugged into,
 * and the host ports that reach into it.
 *
 * Both halves are host-level, not per container, which is why they live in a
 * tab of their own: a forward belongs to the phone's port 8080, and the LAN
 * membership belongs to the phone's interface, no matter how many containers
 * come and go behind them.
 */
@Composable
fun NetworkScreen(
    modifier: Modifier = Modifier,
    bottomBarInset: Dp = 0.dp,
    isRootAvailable: Boolean = true,
    isBackendAvailable: Boolean = true,
    isKernelSupported: Boolean = true,
) {
    /* Same three gates the Panel uses, in the same order: nothing on this page
     * works without a root shell, and there is no shell without the backend.
     * The content composable is skipped entirely while blocked, so its
     * LaunchedEffect cannot fire root commands on a host that cannot run one. */
    when {
        !isRootAvailable ->
            RootUnavailableState(modifier = modifier.padding(bottom = bottomBarInset))
        !isBackendAvailable ->
            ErrorState(modifier = modifier.padding(bottom = bottomBarInset))
        !isKernelSupported ->
            KernelUnsupportedState(modifier = modifier.padding(bottom = bottomBarInset))
        else -> NetworkScreenContent(modifier, bottomBarInset)
    }
}

@Composable
private fun NetworkScreenContent(modifier: Modifier = Modifier, bottomBarInset: Dp = 0.dp) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var status by remember { mutableStateOf<HostLanStatus?>(null) }
    var forwards by remember { mutableStateOf<List<ForwardStatus>>(emptyList()) }
    var running by remember { mutableStateOf<List<RunningContainer>>(emptyList()) }
    var forwardingOn by remember { mutableStateOf(true) }
    var routeWarning by remember { mutableStateOf<Int?>(null) }
    var staticLease by remember { mutableStateOf(StaticLeaseConfig()) }
    var busyStatic by remember { mutableStateOf(false) }
    var showStaticDialog by remember { mutableStateOf(false) }
    var busyLan by remember { mutableStateOf(false) }
    var busyForwarding by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<HostForward?>(null) }
    var deleting by remember { mutableStateOf<HostForward?>(null) }
    var chosenBridge by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }

    suspend fun refresh() {
        val st = HostNetworkManager.status()
        status = st
        if (chosenBridge == null) chosenBridge = st?.bridges?.firstOrNull()?.name
        val lanPrefix = st?.ip?.takeIf { it.isNotBlank() }?.substringBeforeLast('.')?.plus(".")
        running = HostNetworkManager.runningContainers(lanPrefix)
        forwardingOn = HostNetworkManager.forwardingEnabled()
        staticLease = HostNetworkManager.staticLeaseConfig()
        forwards = HostNetworkManager.forwardStates(
            HostNetworkManager.listForwards(), running, forwardingOn)
        routeWarning = when (HostNetworkManager.returnRouteState(st, running)) {
            ReturnRouteState.READY, ReturnRouteState.NOT_NEEDED -> null
            ReturnRouteState.NO_LAN -> R.string.forward_route_no_lan
            ReturnRouteState.NO_GATEWAY -> R.string.forward_route_no_gateway
            ReturnRouteState.MISSING -> R.string.forward_route_missing
        }
    }

    LaunchedEffect(Unit) {
        // Read first, repair second. The card can show the lease, the rules and
        // their real state from two cheap reads; re-installing rules or running
        // a command inside the gateway is only worth doing once one of those
        // reads says something is off, and both steps check before they touch
        // anything.
        refresh()
        if (HostNetworkManager.applyAll()) refresh()
        // A container that came back after a reboot also came back without the
        // route that makes forwarded connections answerable.
        HostNetworkManager.syncGatewayRoute(status, running)
        refresh()
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 88.dp + bottomBarInset),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
        HostLanCard(
            status = status,
            busy = busyLan,
            busyStatic = busyStatic,
            chosen = chosenBridge,
            static = staticLease,
            onChoose = { chosenBridge = it },
            onEditStatic = { showStaticDialog = true },
            onToggle = { want ->
                scope.launch {
                    busyLan = true
                    notice = null
                    if (want) {
                        if (!HostNetworkManager.join(chosenBridge)) {
                            notice = context.getString(R.string.host_lan_failed)
                        } else {
                            // join comes back with a lease, but a gateway that is
                            // still starting can hand one out a heartbeat later.
                            var polls = 0
                            while (polls < LEASE_POLLS && status?.hasAddress != true) {
                                delay(LEASE_POLL_MS)
                                refresh()
                                polls++
                            }
                            if (status?.hasAddress != true)
                                notice = context.getString(R.string.host_lan_late)
                            HostNetworkManager.syncGatewayRoute(status, running)
                        }
                    } else {
                        if (!HostNetworkManager.leave())
                            notice = context.getString(R.string.host_lan_failed)
                    }
                    refresh()
                    busyLan = false
                }
            }
        )

        ForwardingCard(
            enabled = forwardingOn,
            busy = busyForwarding,
            routeWarning = routeWarning,
            onFixRoute = {
                scope.launch {
                    notice = null
                    val st = status
                    val ok = if (st?.hasAddress != true) {
                        HostNetworkManager.join(chosenBridge) &&
                            HostNetworkManager.syncGatewayRoute(
                                HostNetworkManager.status(),
                                HostNetworkManager.runningContainers(null)
                            )
                    } else {
                        HostNetworkManager.syncGatewayRoute(st, running)
                    }
                    if (!ok)
                        notice = context.getString(R.string.forward_route_fix_failed)
                    refresh()
                }
            },
            entries = forwards,
            running = running,
            onDelete = { rule -> deleting = rule },
            onEdit = { rule -> editing = rule },
            onToggle = { want ->
                scope.launch {
                    busyForwarding = true
                    notice = null
                    if (!HostNetworkManager.setForwardingEnabled(want))
                        notice = context.getString(R.string.port_forward_failed)
                    refresh()
                    busyForwarding = false
                    if (want) HostNetworkManager.syncGatewayRoute(status, running)
                }
            }
        )

        notice?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }

        FloatingActionButton(
            onClick = { if (!busyForwarding) adding = true },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 24.dp, bottom = bottomBarInset + 16.dp)
        ) {
            Icon(
                Icons.Default.Add,
                contentDescription = context.getString(R.string.port_forward_add)
            )
        }
    }

    if (showStaticDialog) {
        StaticNetworkDialog(
            initialIp = staticLease.ip,
            initialHostname = staticLease.hostname,
            onDismiss = { showStaticDialog = false },
            onConfirm = { ip, hostname ->
                showStaticDialog = false
                scope.launch {
                    busyStatic = true
                    notice = null
                    if (!HostNetworkManager.setStaticNetwork(ip, hostname))
                        notice = context.getString(R.string.autoboot_failed)
                    refresh()
                    busyStatic = false
                }
            }
        )
    }

    editing?.let { rule ->
        /* A stopped container is not in the running list, but its rule still
         * has a name and an address. Keep it selectable so the whole rule can
         * be edited, not only the ports of a live container. */
        val targets = if (running.any { it.name == rule.container }) running
                      else running + RunningContainer(rule.container, rule.containerIp)
        ForwardDialog(
            containers = targets,
            existing = forwards.map { it.rule },
            initial = rule,
            onDismiss = { editing = null },
            onConfirm = { updated ->
                editing = null
                scope.launch {
                    if (!HostNetworkManager.updateForward(rule, updated, status?.subnet))
                        notice = context.getString(R.string.port_forward_failed)
                    else
                        HostNetworkManager.syncGatewayRoute(status, running)
                    refresh()
                }
            }
        )
    }

    if (adding) {
        ForwardDialog(
            containers = running,
            existing = forwards.map { it.rule },
            onDismiss = { adding = false },
            onConfirm = { rule ->
                adding = false
                scope.launch {
                    if (!HostNetworkManager.addForward(rule, status?.subnet))
                        notice = context.getString(R.string.port_forward_failed)
                    else
                        HostNetworkManager.syncGatewayRoute(status, running)
                    refresh()
                }
            }
        )
    }

    deleting?.let { rule ->
        ForwardDeleteDialog(
            rule = rule,
            onDismiss = { deleting = null },
            onConfirm = {
                deleting = null
                scope.launch {
                    HostNetworkManager.removeForward(rule)
                    refresh()
                }
            }
        )
    }
}

@Composable
private fun CardHeader(
    icon: ImageVector,
    title: String,
    subtitle: String,
    trailing: @Composable () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Surface(
            modifier = Modifier.size(36.dp),
            shape = RoundedCornerShape(11.dp),
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)),
            tonalElevation = 0.dp
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    icon,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
            )
        }
        trailing()
    }
}

@Composable
private fun OnlinePill() {
    val context = LocalContext.current
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)),
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Box(
                Modifier
                    .size(5.dp)
                    .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(999.dp))
            )
            Text(
                context.getString(R.string.host_lan_online),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
private fun LabeledValue(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
        )
        Text(value, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun HostLanCard(
    status: HostLanStatus?,
    busy: Boolean,
    busyStatic: Boolean,
    chosen: String?,
    static: StaticLeaseConfig,
    onEditStatic: () -> Unit,
    onChoose: (String) -> Unit,
    onToggle: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val joined = status?.joined == true
    val bridges = status?.bridges.orEmpty()
    val statusLine = when {
        status == null -> context.getString(R.string.host_lan_unknown)
        joined && status.bridge.isNotBlank() ->
            context.getString(R.string.host_lan_state_joined, status.bridge)
        else -> context.getString(R.string.host_lan_state_idle)
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
        tonalElevation = 0.dp
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            CardHeader(
                icon = Icons.Default.Lan,
                title = context.getString(R.string.host_lan_title),
                subtitle = statusLine
            ) {
                Switch(
                    checked = joined,
                    onCheckedChange = onToggle,
                    enabled = !busy && (joined || bridges.isNotEmpty())
                )
            }

            when {
                status == null -> Unit
                joined && status.hasAddress -> {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f)),
                        tonalElevation = 0.dp
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(verticalAlignment = Alignment.Bottom) {
                                Text(
                                    status.ip,
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                if (status.prefix > 0) {
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        "/${status.prefix}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                        modifier = Modifier.padding(bottom = 3.dp)
                                    )
                                }
                                Spacer(Modifier.weight(1f))
                                OnlinePill()
                            }
                            Row(Modifier.fillMaxWidth()) {
                                LabeledValue(
                                    label = context.getString(R.string.host_lan_gateway),
                                    value = if (status.gateway.isNotBlank() && status.gateway != "0.0.0.0")
                                        status.gateway else "—",
                                    modifier = Modifier.weight(1f)
                                )
                                LabeledValue(
                                    label = context.getString(R.string.host_lan_bridge),
                                    value = status.bridge.ifBlank { "—" },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (static.staticConfigured) {
                                HorizontalDivider(
                                    thickness = 1.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Router,
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                                    )
                                    Text(
                                        context.getString(
                                            R.string.host_lan_static_route,
                                            static.subnet,
                                            static.ip
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }
                }
                joined -> Text(
                    context.getString(R.string.host_lan_waiting),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                bridges.isEmpty() -> Text(
                    context.getString(R.string.host_lan_no_lan),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                else -> {
                    if (bridges.size > 1) {
                        val selected = bridges.firstOrNull { it.name == chosen } ?: bridges.first()
                        DsDropdown(
                            label = context.getString(R.string.host_lan_bridge_label),
                            selected = selected,
                            options = bridges,
                            displayName = { bridgeLabel(context, it) },
                            onSelect = { onChoose(it.name) },
                            enabled = !busy
                        )
                    } else {
                        Text(
                            bridgeLabel(context, bridges.first()),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                        )
                    }
                    Text(
                        context.getString(if (bridges.size > 1) R.string.host_lan_pick else R.string.host_lan_intro),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            val quiet = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
            Surface(
                onClick = onEditStatic,
                enabled = !busy && !busyStatic,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f)),
                tonalElevation = 0.dp
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Router,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            context.getString(R.string.host_lan_static_row_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (static.staticConfigured) {
                            Text(
                                "${static.ip}  ·  ${static.hostname.ifBlank { context.getString(R.string.host_lan_static_noname) }}",
                                style = MaterialTheme.typography.bodySmall,
                                color = quiet,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        } else {
                            Text(
                                context.getString(R.string.host_lan_static_off),
                                style = MaterialTheme.typography.bodySmall,
                                color = quiet
                            )
                        }
                    }
                    Icon(
                        Icons.Default.ChevronRight,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                    )
                }
            }
        }
    }
}

@Composable
private fun StaticNetworkDialog(
    initialIp: String,
    initialHostname: String,
    onDismiss: () -> Unit,
    onConfirm: (String, String) -> Unit,
) {
    val context = LocalContext.current
    var ip by remember { mutableStateOf(initialIp) }
    var hostname by remember { mutableStateOf(initialHostname) }

    fun validIp(text: String): Boolean {
        if (text.isBlank()) return true
        val octets = text.split('.')
        return octets.size == 4 && octets.all {
            it.isNotEmpty() && it.all { ch -> ch.isDigit() } && it.toIntOrNull() in 0..255
        }
    }

    val ipOk = validIp(ip)
    val hostnameOk = hostname.isBlank() ||
        hostname.matches(Regex("[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?"))

    DsDialog(
        onDismiss = onDismiss,
        footer = {
            DialogFooterRow(
                dismissLabel = context.getString(R.string.cancel),
                confirmLabel = context.getString(R.string.add),
                onDismiss = onDismiss,
                onConfirm = { onConfirm(ip, hostname) },
                confirmEnabled = ipOk && hostnameOk
            )
        }
    ) {
        Text(
            context.getString(R.string.host_lan_static_title),
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.titleLarge
        )
        Text(
            context.getString(R.string.host_lan_static_clear_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        OutlinedTextField(
            value = ip,
            onValueChange = { ip = it },
            label = { Text(context.getString(R.string.autoboot_ip)) },
            placeholder = { Text(context.getString(R.string.autoboot_ip_hint)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            colors = DsTextFieldDefaults.colors()
        )
        OutlinedTextField(
            value = hostname,
            onValueChange = { hostname = it },
            label = { Text(context.getString(R.string.autoboot_hostname)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            colors = DsTextFieldDefaults.colors()
        )
        if (!ipOk || !hostnameOk) {
            Text(
                context.getString(
                    if (!ipOk) R.string.autoboot_bad_ip else R.string.autoboot_bad_hostname
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}

/**
 * The forwarding master switch, rule list and its actions, in one card: the
 * switch belongs to the port section the way the LAN switch belongs to its own.
 */
@Composable
private fun ForwardingCard(
    enabled: Boolean,
    busy: Boolean,
    routeWarning: Int?,
    onFixRoute: () -> Unit,
    entries: List<ForwardStatus>,
    running: List<RunningContainer>,
    onDelete: (HostForward) -> Unit,
    onEdit: (HostForward) -> Unit,
    onToggle: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val groups = groupForwards(entries, running)
    val attention = entries.count { it.state != ForwardState.ACTIVE }
    val summary = when {
        entries.isEmpty() -> context.getString(R.string.port_forwards_empty)
        !enabled -> context.getString(
            R.string.forward_summary, groups.size, entries.size,
            context.getString(R.string.forward_summary_off)
        )
        attention > 0 -> context.getString(
            R.string.forward_summary, groups.size, entries.size,
            context.getString(R.string.forward_summary_attention, attention)
        )
        else -> context.getString(
            R.string.forward_summary, groups.size, entries.size,
            context.getString(R.string.forward_summary_active)
        )
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
        tonalElevation = 0.dp
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            CardHeader(
                icon = Icons.Default.SwapHoriz,
                title = context.getString(R.string.port_forwarding),
                subtitle = summary
            ) {
                Switch(checked = enabled, onCheckedChange = onToggle, enabled = !busy)
            }
            Text(
                context.getString(R.string.port_forwards_intro),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
            )
            if (!enabled) {
                Text(
                    context.getString(R.string.forward_off_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            if (enabled && entries.isNotEmpty() && routeWarning != null) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.error.copy(alpha = 0.08f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.2f)),
                    tonalElevation = 0.dp
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Default.Warning,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.error
                        )
                        Text(
                            context.getString(routeWarning),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f)
                        )
                        Surface(
                            onClick = onFixRoute,
                            shape = RoundedCornerShape(9.dp),
                            color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                            tonalElevation = 0.dp
                        ) {
                            Text(
                                context.getString(R.string.forward_route_fix),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                            )
                        }
                    }
                }
            }

            when {
                entries.isEmpty() -> Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        Icons.Default.SwapHoriz,
                        contentDescription = null,
                        modifier = Modifier.size(28.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                    )
                    Text(
                        context.getString(R.string.port_forwards_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                else -> {
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        groups.forEach { group ->
                            ForwardGroupBlock(
                                group = group,
                                onEdit = onEdit,
                                onDelete = onDelete
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Rules of one container, in the order the eye scans them: host port ascending. */
private data class ForwardGroup(
    val container: String,
    val ip: String,
    val running: Boolean,
    val entries: List<ForwardStatus>,
)

private fun groupForwards(
    entries: List<ForwardStatus>,
    running: List<RunningContainer>,
): List<ForwardGroup> {
    val live = running.associateBy { it.name }
    val byContainer = entries.groupBy { it.rule.container }
    return byContainer.map { (name, list) ->
        val liveIp = live[name]?.ip
        ForwardGroup(
            container = name,
            ip = liveIp?.takeIf { it.isNotBlank() } ?: list.first().rule.containerIp,
            running = live.containsKey(name),
            entries = list.sortedWith(
                compareBy(
                    { it.rule.hostPort },
                    { if (it.rule.proto == "tcp") 0 else 1 },
                    { it.rule.containerPort }
                )
            )
        )
    }.sortedWith(compareBy({ if (it.running) 0 else 1 }, { it.container.lowercase() }))
}

@Composable
private fun ForwardGroupBlock(
    group: ForwardGroup,
    onEdit: (HostForward) -> Unit,
    onDelete: (HostForward) -> Unit,
) {
    val context = LocalContext.current
    val stopped = !group.running
    val muted = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
    val headerTint = if (stopped) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                     else MaterialTheme.colorScheme.primary

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                painter = IconUtils.getDistroIcon(group.container),
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = headerTint
            )
            Spacer(Modifier.width(7.dp))
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    group.container,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (group.ip.isNotBlank()) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        group.ip,
                        style = MaterialTheme.typography.labelSmall,
                        color = muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Text(
                context.getString(
                    if (group.running) R.string.forward_group_running
                    else R.string.forward_group_stopped,
                    group.entries.size
                ),
                style = MaterialTheme.typography.labelSmall,
                color = if (stopped) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f) else muted,
                maxLines = 1
            )
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f)),
            tonalElevation = 0.dp
        ) {
            Column(Modifier.alpha(if (stopped) 0.6f else 1f)) {
                group.entries.forEachIndexed { index, entry ->
                    if (index > 0) {
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 12.dp),
                            thickness = 1.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
                        )
                    }
                    ForwardGroupRow(
                        entry = entry,
                        showStopped = group.running,
                        onEdit = { onEdit(entry.rule) },
                        onDelete = { onDelete(entry.rule) }
                    )
                }
            }
        }
    }
}

@Composable
private fun ForwardGroupRow(
    entry: ForwardStatus,
    showStopped: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val rule = entry.rule
    val muted = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
    val stateLabel = when (entry.state) {
        ForwardState.ACTIVE -> null
        ForwardState.INACTIVE -> context.getString(R.string.forward_state_inactive)
        ForwardState.DRIFTED -> context.getString(R.string.forward_state_drifted)
        ForwardState.STOPPED -> if (showStopped) context.getString(R.string.forward_state_stopped) else null
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    rule.hostLabel,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    "→",
                    style = MaterialTheme.typography.bodySmall,
                    color = muted
                )
                Text(
                    rule.containerLabel,
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    rule.proto.uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    color = muted,
                    modifier = Modifier
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f), RoundedCornerShape(5.dp))
                        .padding(horizontal = 5.dp, vertical = 1.dp)
                )
                if (stateLabel != null) {
                    Text(
                        stateLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 1,
                        modifier = Modifier
                            .background(
                                MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
                                RoundedCornerShape(999.dp)
                            )
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
            if (rule.note.isNotBlank()) {
                Text(
                    rule.note,
                    style = MaterialTheme.typography.bodySmall,
                    color = muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        IconButton(onClick = onEdit, modifier = Modifier.size(34.dp)) {
            Icon(
                Icons.Default.Edit,
                contentDescription = context.getString(R.string.forward_edit),
                modifier = Modifier.size(17.dp),
                tint = muted
            )
        }
        IconButton(onClick = onDelete, modifier = Modifier.size(34.dp)) {
            Icon(
                Icons.Default.Delete,
                contentDescription = context.getString(R.string.delete_item, rule.hostLabel),
                modifier = Modifier.size(17.dp),
                tint = MaterialTheme.colorScheme.error
            )
        }
    }
}

private fun bridgeLabel(context: android.content.Context, bridge: LanBridge): String =
    "${bridge.name}  ·  " + context.getString(R.string.host_lan_members, bridge.members)

/** Removing a rule rewrites the kernel and the saved file, so ask first. */
@Composable
private fun ForwardDeleteDialog(
    rule: HostForward,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val context = LocalContext.current
    DsDialog(
        onDismiss = onDismiss,
        borderColor = MaterialTheme.colorScheme.error.copy(alpha = 0.3f),
        footer = {
            DialogFooterRow(
                dismissLabel = context.getString(R.string.cancel),
                confirmLabel = context.getString(R.string.forward_delete_confirm),
                onDismiss = onDismiss,
                onConfirm = onConfirm,
                destructive = true
            )
        }
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                Icons.Default.Delete,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(24.dp)
            )
            Text(
                context.getString(R.string.forward_delete_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
        }
        Text(
            context.getString(
                R.string.forward_delete_message,
                rule.hostLabel,
                "${rule.container}:${rule.containerLabel}"
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ForwardDialog(
    containers: List<RunningContainer>,
    existing: List<HostForward>,
    onDismiss: () -> Unit,
    onConfirm: (HostForward) -> Unit,
    initial: HostForward? = null,
) {
    val context = LocalContext.current
    var target by remember {
        mutableStateOf(initial?.let { r -> containers.firstOrNull { it.name == r.container } }
            ?: containers.firstOrNull())
    }
    var hostPort by remember { mutableStateOf(initial?.hostLabel.orEmpty()) }
    var containerPort by remember { mutableStateOf(initial?.containerLabel.orEmpty()) }
    var proto by remember { mutableStateOf(initial?.proto ?: "tcp") }
    var note by remember { mutableStateOf(initial?.note.orEmpty()) }

    /* "8080" or "2000:2010" → (first port, how many). Accept the old hyphen
     * spelling too, so a rule saved before the change can still be edited. */
    fun parseSpan(v: String): Pair<Int, Int>? {
        val parts = v.split(':', '-', limit = 2)
        val first = parts[0].toIntOrNull() ?: return null
        val last = parts.getOrNull(1)?.toIntOrNull() ?: first
        if (first !in 1..65535 || last !in 1..65535 || last < first)
            return null
        return first to (last - first + 1)
    }

    val hostSpan = parseSpan(hostPort)
    val targetSpan = parseSpan(containerPort)
    /* Both sides move together, one container port per host port. A single
     * container port under a span is the base of the target span; a target
     * span must be exactly as long as the host one. */
    val portsOk = hostSpan != null && (
        containerPort.isBlank() || targetSpan != null &&
            (targetSpan.second == 1 || targetSpan.second == hostSpan.second)
        )
    val spanMismatch = hostSpan != null && targetSpan != null &&
        targetSpan.second > 1 && targetSpan.second != hostSpan.second

    /* Two rules whose host ports overlap on the same protocol fight over the
     * same DNAT match: whichever iptables installed first wins, so one silently
     * shadows the other. Reject any overlap before a rule can be added. When
     * editing, exclude the rule being replaced (HostForward is a data class,
     * so == compares its fields even if the list was refreshed meanwhile). */
    val conflict: HostForward? = hostSpan?.let { (first, count) ->
        val last = first + count - 1
        existing.firstOrNull { other ->
            other != initial && other.proto == proto &&
                first <= other.hostLast && other.hostPort <= last
        }
    }
    val hasConflict = conflict != null
    val canAdd = target != null && target?.ip?.isNotBlank() == true && portsOk && !hasConflict

    DsDialog(
        onDismiss = onDismiss,
        footer = {
            DialogFooterRow(
                dismissLabel = context.getString(R.string.cancel),
                confirmLabel = context.getString(
                    if (initial == null) R.string.add else R.string.save_changes
                ),
                onDismiss = onDismiss,
                onConfirm = {
                    val t = target ?: return@DialogFooterRow
                    val host = hostSpan ?: return@DialogFooterRow
                    val targetPorts = when {
                        containerPort.isBlank() -> host
                        else -> targetSpan ?: return@DialogFooterRow
                    }
                    onConfirm(
                        HostForward(
                            proto = proto,
                            hostPort = host.first,
                            container = t.name,
                            containerIp = t.ip,
                            containerPort = targetPorts.first,
                            count = host.second,
                            note = note,
                        )
                    )
                },
                confirmEnabled = canAdd
            )
        }
    ) {
        Text(
            context.getString(
                if (initial == null) R.string.port_forward_add else R.string.forward_edit
            ),
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.titleLarge
        )
        Text(
            context.getString(
                if (initial == null) R.string.port_forward_add_intro else R.string.forward_edit_intro
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (containers.isEmpty()) {
            Text(
                context.getString(R.string.port_forward_no_container),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error
            )
            return@DsDialog
        }

        // A dropdown rather than a list of rows: the list grew with every
        // container and pushed the port fields off the dialog.
        DsDropdown(
            label = context.getString(R.string.port_forward_container),
            selected = target ?: containers.first(),
            options = containers,
            displayName = { c ->
                if (c.ip.isBlank()) c.name
                else "${c.name}  ·  ${c.ip}"
            },
            onSelect = { target = it }
        )

        OutlinedTextField(
            value = hostPort,
            onValueChange = { text ->
                if (text.length <= 11 && text.count { it == ':' || it == '-' } <= 1 &&
                    text.all { it.isDigit() || it == ':' || it == '-' })
                    hostPort = text
            },
            label = { Text(context.getString(R.string.port_forward_host_port)) },
            placeholder = { Text("2000:2010") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            colors = DsTextFieldDefaults.colors(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
        )
        OutlinedTextField(
            value = containerPort,
            onValueChange = { text ->
                if (text.length <= 11 && text.count { it == ':' || it == '-' } <= 1 &&
                    text.all { it.isDigit() || it == ':' || it == '-' })
                    containerPort = text
            },
            label = { Text(context.getString(R.string.port_forward_container_port)) },
            placeholder = { Text(hostPort) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            colors = DsTextFieldDefaults.colors(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
        )

        NoteField(note) { note = it }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("tcp", "udp").forEach { p ->
                val selected = proto == p
                Surface(
                    onClick = { proto = p },
                    shape = MaterialTheme.shapes.small,
                    color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                            else MaterialTheme.colorScheme.surfaceContainer
                ) {
                    Text(
                        p.uppercase(),
                        style = MaterialTheme.typography.labelLarge,
                        color = if (selected) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                    )
                }
            }
        }
        if (hostPort.isNotEmpty() && !portsOk) {
            Text(
                context.getString(
                    if (spanMismatch) R.string.port_forward_span_mismatch
                    else R.string.port_forward_bad_port
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        if (conflict != null) {
            Text(
                context.getString(
                    R.string.port_forward_port_conflict,
                    conflict.proto.uppercase(),
                    conflict.hostLabel,
                    conflict.targetLabel
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}

@Composable
private fun NoteField(note: String, onNoteChange: (String) -> Unit) {
    val context = LocalContext.current
    OutlinedTextField(
        value = note,
        onValueChange = { text ->
            if (text.length <= 80 && '|' !in text && '\n' !in text)
                onNoteChange(text)
        },
        label = { Text(context.getString(R.string.port_forward_note)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = DsTextFieldDefaults.colors()
    )
}
