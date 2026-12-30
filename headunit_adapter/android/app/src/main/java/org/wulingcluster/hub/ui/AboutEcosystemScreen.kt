package org.wulingcluster.hub.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.wulingcluster.hub.R

internal data class EcosystemGroup(
    val id: String,
    val name: String,
    val qqGroup: String,
    val summary: String,
    val highlight: String = "",
    @DrawableRes val qrDrawable: Int,
)

internal data class ContributorEntry(
    val title: String,
    val name: String,
    val badgeText: String,
    val accentColor: Color,
    val nonCode: Boolean = false,
) {
    val displayText: String
        get() = "$title：$name"
}

internal object AboutEcosystemData {
    val groups: List<EcosystemGroup> = listOf(
        EcosystemGroup(
            id = "lingfans",
            name = "LingFans 菱粉交流群②",
            qqGroup = "1092334229",
            summary = "菱粉桌面与相关软件交流",
            qrDrawable = R.drawable.qr_lingfans,
        ),
        EcosystemGroup(
            id = "shaobing",
            name = "哨了个兵二群",
            qqGroup = "1071294032",
            summary = "车机哨兵模式与驻车监控",
            qrDrawable = R.drawable.qr_shaobing,
        ),
        EcosystemGroup(
            id = "wuling_link",
            name = "五菱互联投屏",
            qqGroup = "1035045046",
            summary = "五菱互联交流",
            highlight = "需 iOS 车控 / 行车分析软件，进群联系橘佬",
            qrDrawable = R.drawable.qr_wuling_link,
        ),
    )

    val contributors: List<ContributorEntry> = listOf(
        ContributorEntry(
            title = "50car开发者",
            name = "亮哥(syloox)",
            badgeText = "S",
            accentColor = Color(0xFF5BE0B8),
        ),
        ContributorEntry(
            title = "hplay、wuling、mate开发者",
            name = "橘子王(H-BL)",
            badgeText = "橘",
            accentColor = Color(0xFFFF9B54),
        ),
        ContributorEntry(
            title = "wcast、wplay开发者",
            name = "悲伤的洋芋粑(lihangpotato)",
            badgeText = "L",
            accentColor = Color(0xFFC8A6FF),
        ),
        ContributorEntry(
            title = "菱粉桌面开发者",
            name = "stargazer(Fromnowon)",
            badgeText = "F",
            accentColor = Color(0xFF7BC4FF),
        ),
        ContributorEntry(
            title = "哨了个兵开发者",
            name = "#ccffee(ccffee-jc)",
            badgeText = "C",
            accentColor = Color(0xFF71E1CC),
        ),
        ContributorEntry(
            title = "F410S 宝骏云海适配开发者",
            name = "hanwei87",
            badgeText = "H",
            accentColor = Color(0xFF8CD97C),
        ),
        ContributorEntry(
            title = "什么都会的",
            name = "电筒猫（猫姐）",
            badgeText = "电",
            accentColor = Color(0xFFE8A64B),
            nonCode = true,
        ),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AboutEcosystemScreen() {
    var zoomedGroup by remember { mutableStateOf<EcosystemGroup?>(null) }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val columns = if (maxWidth >= 820.dp) 3 else 1
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            AppUpdateCard()

            // 上半区：相关生态与交流群
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Title("相关生态与交流群")
                        Text(
                            "QQ 扫码入群 · 点击二维码放大",
                            color = BizColors.TextSecondary,
                            fontSize = 14.sp,
                        )
                    }
                    Text(
                        "github.com/ccffee-jc/wuling_cluster",
                        color = BizColors.TextSecondary,
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }

                if (columns == 3) {
                    Row(
                        modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        AboutEcosystemData.groups.forEach { group ->
                            EcosystemGroupCard(
                                group = group,
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                                onZoom = { zoomedGroup = group },
                            )
                        }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        AboutEcosystemData.groups.forEach { group ->
                            EcosystemGroupCard(
                                group = group,
                                modifier = Modifier.fillMaxWidth(),
                                onZoom = { zoomedGroup = group },
                            )
                        }
                    }
                }
            }

            // 下半区：贡献者清单（样式一：单卡头像胶囊）
            BizCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Title("贡献者清单")
                            Text(
                                "感谢各位开发与共创伙伴",
                                color = BizColors.TextSecondary,
                                fontSize = 14.sp,
                            )
                        }
                        Text(
                            "共 ${AboutEcosystemData.contributors.size} 位",
                            color = BizColors.TextSecondary,
                            fontSize = 14.sp,
                        )
                    }

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        AboutEcosystemData.contributors.forEach { entry ->
                            ContributorPill(entry)
                        }
                    }
                }
            }
        }
    }

    zoomedGroup?.let { group ->
        StudioDialog(group.name, { zoomedGroup = null }) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(260.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.White)
                        .padding(10.dp),
                ) {
                    Image(
                        painter = painterResource(group.qrDrawable),
                        contentDescription = "${group.name}二维码",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        "QQ 群号：${group.qqGroup}",
                        color = BizColors.Accent,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace,
                    )
                    Text(
                        group.summary,
                        color = BizColors.TextPrimary,
                        fontSize = 16.sp,
                    )
                    if (group.highlight.isNotEmpty()) {
                        Surface(
                            color = BizColors.AccentSoft,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, BizColors.Accent.copy(alpha = 0.5f)),
                        ) {
                            Text(
                                text = group.highlight,
                                color = BizColors.Accent,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }
                    Text(
                        "使用手机 QQ 扫描左侧二维码即可加入",
                        color = BizColors.TextSecondary,
                        fontSize = 14.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun EcosystemGroupCard(
    group: EcosystemGroup,
    modifier: Modifier = Modifier,
    onZoom: () -> Unit,
) {
    Surface(
        modifier = modifier.clickable(onClick = onZoom),
        color = BizColors.Card,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, BizColors.Border),
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(116.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.White)
                    .padding(6.dp),
            ) {
                Image(
                    painter = painterResource(group.qrDrawable),
                    contentDescription = "${group.name}二维码",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit,
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = group.name,
                    color = BizColors.TextPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "群号 ${group.qqGroup}",
                    color = BizColors.Accent,
                    fontSize = 14.sp,
                    fontFamily = FontFamily.Monospace,
                )
                Text(
                    text = group.summary,
                    color = BizColors.TextSecondary,
                    fontSize = 14.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (group.highlight.isNotEmpty()) {
                    Text(
                        text = group.highlight,
                        color = BizColors.TextSecondary,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun ContributorPill(entry: ContributorEntry) {
    Surface(
        color = BizColors.CardSub,
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, BizColors.Border),
    ) {
        Row(
            modifier = Modifier.padding(start = 8.dp, end = 16.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(entry.accentColor.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = entry.badgeText,
                    color = if (BizColors.isDark) entry.accentColor else BizColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "${entry.title}：",
                    color = BizColors.TextSecondary,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = entry.name,
                    color = BizColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
