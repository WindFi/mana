package me.sunzheng.mana.home.bangumi

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.appcompat.graphics.drawable.DrawerArrowDrawable
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.Toolbar
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.CollapsingToolbarLayout
import dagger.hilt.android.AndroidEntryPoint
import me.sunzheng.mana.BangumiDetailsActivity
import me.sunzheng.mana.FavoriteCompact
import me.sunzheng.mana.R
import me.sunzheng.mana.VideoPlayerActivity
import me.sunzheng.mana.core.net.Status
import me.sunzheng.mana.core.net.v2.database.BangumiAndFavorites
import me.sunzheng.mana.core.net.v2.database.BangumiEntity
import me.sunzheng.mana.download.db.DownloadTaskEntity
import me.sunzheng.mana.core.net.v2.database.EpisodeEntity
import me.sunzheng.mana.ui.image.loadUrl
import me.sunzheng.mana.core.net.v2.showToast
import me.sunzheng.mana.databinding.FragmentBangumidetailsBinding
import me.sunzheng.mana.download.engine.DownloadRepository
import me.sunzheng.mana.download.model.DownloadStatus
import me.sunzheng.mana.download.storage.StoragePermissionGate
import me.sunzheng.mana.download.ui.DownloadManagerActivity
import me.sunzheng.mana.download.ui.DownloadNotificationPermission
import me.sunzheng.mana.download.ui.DownloadPathController
import me.sunzheng.mana.utils.ArrarysResourceUtils
import me.sunzheng.mana.utils.PreferenceManager
import java.util.UUID
import javax.inject.Inject

@AndroidEntryPoint
class BangumiDetailsFragment : Fragment() {
    companion object {
        @JvmStatic
        val ARGS_DATA_PARCELABLE = "${BangumiDetailsFragment::class.java.simpleName}_data"
        fun newInstance(data: BangumiEntity?) = BangumiDetailsFragment().apply {
            arguments = Bundle().apply { putParcelable(ARGS_DATA_PARCELABLE, data) }
        }
    }

    var mBannerImageView: ImageView? = null
    var mHeaderCollapsingToolbarLayout: CollapsingToolbarLayout? = null
    var mToolbar: Toolbar? = null
    var mRecyclerView: RecyclerView? = null
    var sharedPreferences: SharedPreferences? = null

    private var _binding: FragmentBangumidetailsBinding? = null
    private val binding: FragmentBangumidetailsBinding get() = _binding!!

    @Inject
    lateinit var downloadRepository: DownloadRepository

    @Inject
    lateinit var storagePermissionGate: StoragePermissionGate

    private lateinit var downloadPathController: DownloadPathController

    val viewModel by viewModels<BangumiDetailsViewModel>()
    lateinit var args: Bundle
    var isJaFirst: Boolean = false

    private var bangumiEntity: BangumiEntity? = null
    private var bangumiAndFavorite: BangumiAndFavorites? = null
    private var episodeCount: Int = 0
    private var downloadTasks: Map<UUID, DownloadTaskEntity> = emptyMap()
    private var latestEpisodes: List<EpisodeEntity> = emptyList()
    private var lastDiscoveryKey: String? = null
    private var lastDiscoveryAtMs: Long = 0L
    private var hasObservedPathConfig: Boolean = false
    private var lastObservedPathRootUri: String? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentBangumidetailsBinding.inflate(
            layoutInflater,
            container,
            false
        )
        return binding.root
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        downloadPathController = DownloadPathController(
            fragment = this,
            repository = downloadRepository,
            permissionGate = storagePermissionGate
        )
        sharedPreferences = requireActivity().getSharedPreferences(
            PreferenceManager.Global.STR_SP_NAME,
            Context.MODE_PRIVATE
        )
        args = savedInstanceState?.getBundle("args") ?: requireArguments()
        isJaFirst = sharedPreferences!!.getBoolean(
            getString(PreferenceManager.Global.RES_JA_FIRST_BOOL),
            false
        )
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val entity = args.getParcelable<BangumiEntity>(ARGS_DATA_PARCELABLE) ?: return
        bangumiEntity = entity
        initToolbar(view)
        initContent(view, entity)
        val name = sharedPreferences
            ?.getString(PreferenceManager.Global.STR_USERNAME, null)
            .orEmpty()

        setOriginName(entity.airWeekday.toInt(), entity.airDate.orEmpty())
        viewModel.ensureDownloadsInitialized()
        viewModel.fetchEpisodeList(entity.id, name).observe(viewLifecycleOwner) { result ->
            binding.progressbar.isVisible = result.code == Status.LOADING
            val episodes = result.data?.map { it.episodeEntity }.orEmpty()
            if (episodes.isNotEmpty()) {
                latestEpisodes = episodes
                triggerDiscoveryIfReady(entity, episodes, force = false)
            }
            when (result.code) {
                Status.SUCCESS -> {
                    episodeCount = result.data?.size ?: 0
                    renderEpisodeLabel()
                    val adapter = ensureAdapter()
                    adapter.submitList(result.data?.sortedBy { episode -> episode.episodeEntity.episodeNo }
                        ?.reversed())
                    adapter.submitDownloadTasks(downloadTasks)
                    fetchFavriouteState(entity.id)
                }

                Status.ERROR -> {
                    result.message?.run {
                        showToast(this)
                    }
                }

                Status.LOADING -> {
                    episodeCount = result.data?.size ?: 0
                    renderEpisodeLabel()
                    val adapter = ensureAdapter()
                    adapter.submitList(result.data)
                    adapter.submitDownloadTasks(downloadTasks)
                    fetchFavriouteState(entity.id)
                }
            }
        }
        viewModel.observeDownloadTasks(entity.id).observe(viewLifecycleOwner) { tasks ->
            downloadTasks = tasks ?: emptyMap()
            (binding.recyclerView.adapter as? EpisodeAdapter)
                ?.submitDownloadTasks(downloadTasks)
        }
        downloadRepository.pathConfig.observe(viewLifecycleOwner) { config ->
            val rootUri = config.activeStorageRootUri
            if (!hasObservedPathConfig) {
                hasObservedPathConfig = true
                lastObservedPathRootUri = rootUri
                return@observe
            }
            if (rootUri != lastObservedPathRootUri) {
                lastObservedPathRootUri = rootUri
                triggerDiscoveryIfReady(entity, latestEpisodes, force = true)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val entity = bangumiEntity ?: return
        viewModel.reconcileDownloads(entity.id)
        triggerDiscoveryIfReady(entity, latestEpisodes, force = false)
    }

    private fun triggerDiscoveryIfReady(
        bangumi: BangumiEntity,
        episodes: List<EpisodeEntity>,
        force: Boolean
    ) {
        if (episodes.isEmpty()) return
        val rootUri = downloadRepository.getPathConfig().activeStorageRootUri
        val key = buildLocalDiscoveryKey(bangumi.id, rootUri, episodes.map { it.id })
        val now = System.currentTimeMillis()
        if (!shouldTriggerLocalDiscovery(lastDiscoveryKey, lastDiscoveryAtMs, key, now, force)) {
            return
        }
        lastDiscoveryKey = key
        lastDiscoveryAtMs = now
        viewModel.discoverDownloadedEpisodes(bangumi, episodes)
    }

    override fun onDestroyView() {
        mainHandler.removeCallbacksAndMessages(null)
        hasObservedPathConfig = false
        lastObservedPathRootUri = null
        super.onDestroyView()
        _binding = null
    }

    private fun ensureAdapter(): EpisodeAdapter {
        (binding.recyclerView.adapter as? EpisodeAdapter)?.let { return it }
        val adapter = EpisodeAdapter(
            onItemClickListener = { _, position, _, model ->
                mainHandler.postDelayed({
                    openPlayer(model.id, position)
                }, 300)
            },
            onDownloadClickListener = { episode, task ->
                onDownloadClicked(episode, task)
            }
        )
        binding.recyclerView.adapter = adapter
        return adapter
    }

    private fun onDownloadClicked(episode: EpisodeEntity, task: DownloadTaskEntity?) {
        val status = task?.downloadStatus ?: DownloadStatus.NOT_STARTED
        if (status == DownloadStatus.COMPLETED) {
            openPlayer(episode.id, positionOf(episode.id))
            return
        }
        val bangumi = bangumiEntity ?: return
        if (status == DownloadStatus.PENDING || status == DownloadStatus.DOWNLOADING) {
            viewModel.toggleDownload(episode, bangumi)
            return
        }
        val hostActivity = activity ?: return
        DownloadNotificationPermission.ensure(hostActivity)
        downloadPathController.runWithPrecheck(listOfNotNull(task)) {
            if (isAdded) {
                viewModel.toggleDownload(episode, bangumi)
            }
        }
    }

    private fun positionOf(episodeId: UUID): Int {
        val adapter = binding.recyclerView.adapter as? EpisodeAdapter ?: return 0
        return adapter.currentList.indexOfFirst { it.episodeEntity.id == episodeId }
            .takeIf { it >= 0 } ?: 0
    }

    private fun openPlayer(episodeId: UUID, position: Int) {
        if (!isAdded) return
        val context = context ?: return
        val bangumi = bangumiEntity ?: return
        VideoPlayerActivity.newInstance(
            context,
            bangumiId = bangumi.id,
            episodeId = episodeId,
            position = position
        ).run {
            context.startActivity(this)
        }
    }

    private fun fetchFavriouteState(id: UUID) {
        viewModel.queryBangumiAndFavorite(id)
            .observe(viewLifecycleOwner) { dataView ->
                renderBangumiModel(dataView)
                dataView?.run { setFavouriteStatus(state.status) }
            }
    }

    private fun initToolbar(view: View) {
        mToolbar = view.findViewById(R.id.toolbar)
        mBannerImageView = view.findViewById(R.id.banner_imageview)
        mHeaderCollapsingToolbarLayout = view.findViewById(R.id.header_collaspingtoolbarlayout)
        binding.toolbar.navigationIcon =
            DrawerArrowDrawable(requireContext()).apply { progress = 1f }
        binding.toolbar.setNavigationOnClickListener {
            requireActivity().onBackPressedDispatcher.onBackPressed()
        }
        binding.toolbar.inflateMenu(R.menu.bangumi_details_menu)
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_download_manager -> {
                    startActivity(
                        Intent(requireContext(), DownloadManagerActivity::class.java)
                    )
                    true
                }

                else -> false
            }
        }
    }

    private fun initContent(view: View, entity: BangumiEntity) {
        mRecyclerView = view.findViewById(R.id.recycler_view)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            binding.bangumidetailsAblumImageview.transitionName =
                BangumiDetailsActivity.PAIR_IMAGE_STR
        }
        entity.run {
            coverImage?.run {
                val coverUrl = url ?: entity.cover ?: ""
                binding.bangumidetailsAblumImageview.loadUrl(coverUrl)
                binding.bannerImageview.loadUrl(coverUrl)
            }
            binding.toolbar.title = if (isJaFirst) name!! else nameCn!!
            binding.bangumidetailsNameTextview.text = if (isJaFirst) nameCn!! else name!!
        }

        binding.bangumidetailsFaviortestatusTextview.setOnClickListener {
            val popupMenu = PopupMenu(
                requireContext(), binding.bangumidetailsFaviortestatusTextview
            )
            popupMenu.inflate(R.menu.favorite)
            popupMenu.setOnMenuItemClickListener(PopupMenu.OnMenuItemClickListener { item ->
                if (item.title == binding.bangumidetailsFaviortestatusTextview.text) return@OnMenuItemClickListener false

                var status = 0
                if (item.itemId == R.id.pop_uncollection) {
                    status = 0
                } else if (item.itemId == R.id.pop_wish) {
                    status = 1
                } else if (item.itemId == R.id.pop_watched) {
                    status = 2
                } else if (item.itemId == R.id.pop_watching) {
                    status = 3
                } else if (item.itemId == R.id.pop_pause) {
                    status = 4
                } else if (item.itemId == R.id.pop_abanoned) {
                    status = 5
                }
                val model = bangumiAndFavorite ?: return@OnMenuItemClickListener true
                viewModel.updateBangumiFavoriteState(
                    model.entity.id,
                    status
                ).observe(viewLifecycleOwner) {
                    binding.progressbar.isVisible = it.code == Status.LOADING
                    when (it.code) {
                        Status.SUCCESS -> {
                            model.state.status = status
                            setFavouriteStatus(status)
                        }

                        Status.LOADING -> {
                            setFavouriteStatus(status)
                        }

                        Status.ERROR -> {
                            setFavouriteStatus(model.state.status)
                        }
                    }
                }
                true
            })
            popupMenu.show()
        }
        binding.recyclerView.isNestedScrollingEnabled = false
    }

    /**
     * 迁移前由布局绑定表达式设置标题 / 中文名 / 简介；现在集中手动渲染，保持同一取值语义。
     */
    private fun renderBangumiModel(model: BangumiAndFavorites?) {
        bangumiAndFavorite = model
        model ?: return
        binding.toolbar.title = model.entity.name
        binding.bangumidetailsNameTextview.text = model.entity.nameCn
        binding.bangumidetailsSummaryTextview.text = model.entity.summary
        renderEpisodeLabel()
    }

    private fun renderEpisodeLabel() {
        val model = bangumiAndFavorite ?: return
        binding.bangumidetailsEpisodeLabelTextview.text = getString(
            R.string.title_episode_textview,
            episodeCount,
            model.entity.eps
        )
    }

    fun setOriginName(day: Int, etc: CharSequence) {
        val dayInWeek = ArrarysResourceUtils.dayInWeek(requireActivity(), day)
        val resultString =
            requireActivity().getString(R.string.formatter_day_airdate, etc, dayInWeek)
        binding.bangumidetailsOriginnameTextview.text = resultString
    }

    fun setFavouriteStatus(status: Int) {
        FavoriteCompact.setFavorite(status, binding.bangumidetailsFaviortestatusTextview)
    }

    private fun getNavigationBarHeight(orientation: Int): Int {
        if (orientation == Configuration.ORIENTATION_LANDSCAPE) return 0
        val resources = requireContext().resources
        val id = resources.getIdentifier(
            if (orientation == Configuration.ORIENTATION_PORTRAIT) "navigation_bar_height" else "navigation_bar_height_landscape",
            "dimen",
            "android"
        )
        return if (id > 0) {
            resources.getDimensionPixelSize(id)
        } else 0
    }
}
