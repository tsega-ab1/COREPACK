package com.corepack.pet.workspace

import android.content.Context
import com.corepack.pet.PetAgent
import com.corepack.pet.PetModules
import com.corepack.pet.PetStores
import com.corepack.pet.Prefs
import com.corepack.pet.agent.Capability
import com.corepack.pet.agent.Tool
import java.io.File

/** The one place that knows about Android for the workspace builder. Everything else in this package is plain Kotlin. */
object WorkspaceHub {
    /** Set by ChatActivity while it is on screen, so request_input can show its form there. */
    @Volatile var asker: FormAsker? = null

    /** A workspace the pet asked to open. The Workspaces screen picks it up and clears it. */
    @Volatile var openRequest: String? = null

    private var env: WorkspaceEnv? = null
    private var contract: Contract? = null
    private var store: WorkspaceStore? = null
    private var proposals: ProposalStore? = null
    private var vault: SecretVault? = null

    private fun dir(app: Context) = File(app.applicationContext.filesDir, "workspace")

    @Synchronized
    fun contract(app: Context): Contract = contract ?: Contract.load(AssetContractFiles(app.applicationContext.assets)).also { contract = it }

    @Synchronized
    fun store(app: Context): WorkspaceStore = store ?: WorkspaceStore(File(dir(app), "boards")).also { store = it }

    @Synchronized
    fun proposals(app: Context): ProposalStore = proposals ?: ProposalStore(File(dir(app), "proposals.json")).also { proposals = it }

    @Synchronized
    fun vault(app: Context): SecretVault =
        vault ?: SecretVault(FileSecretStore(File(dir(app), "vault.json")), AesGcmCipher(AndroidKeystoreKey.getOrCreate())).also { vault = it }

    /** Tools exactly as they are, without the "ask first" wrapper: the user has just approved the action on its card. */
    fun rawTools(app: Context): List<Tool> {
        val a = app.applicationContext
        val on = PetStores.capabilities(a)
        return PetModules.builtin(a, PetAgent.facts(a))
            .filter { it.capability != Capability.WORKSPACES && (it.capability == null || it.capability in on) }
            .flatMap { it.tools() }
    }

    @Synchronized
    fun env(app: Context): WorkspaceEnv {
        env?.let { return it }
        val a = app.applicationContext
        val c = contract(a)
        val v = vault(a)
        val gateway = PetModules.gateway(a)
        val remote = CachedTools(gateway)
        val local = LocalSources(PetStores.tasks(a), PetStores.reminders(a), PetStores.notes(a), proposals(a))
        val source = ValidatingSource(CompositeSource(local, GatewaySource(gateway, v) { Prefs.baseUrl(a) }), c)
        return WorkspaceEnv(
            contract = c, store = store(a), proposals = proposals(a), vault = v,
            remoteTools = { remote.get() }, source = source,
            asker = { asker }, confirmer = { PetAgent.toolConfirmer },
            knownToolNames = { rawTools(a).map { it.spec.name }.toSet() },
            opener = { id -> openRequest = id; true },
        ).also { env = it }
    }
}
