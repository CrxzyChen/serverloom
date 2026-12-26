package veil.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
private fun Options(options:List<VeilOption>,value:String?,onSelect:(String)->Unit,onDismiss:()->Unit) {
    val s=LocalVeil.current
    if(options.isEmpty())Text("暂无选项",Modifier.padding(16.dp),color=s.colors.sub)
    for(option in options){
        val selected=option.id==value
        DropdownMenuItem(text={Text(option.label,color=when{
            !option.enabled->s.colors.disabled
            selected->s.colors.link
            else->s.colors.ink
        })},onClick={onDismiss();onSelect(option.id)},enabled=option.enabled,
            leadingIcon=option.icon?.let{code->{VeilIcon(code)}},
            trailingIcon=if(selected){{VeilIcon("B040",tint=s.colors.link)}}else null,
            modifier=Modifier.heightIn(min=s.size.option.dp).clip(RoundedCornerShape(12.dp))
                .background(if(selected)s.colors.solidSelect else Color.Transparent)
                .semantics{this.selected=selected})
    }
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MenuControl(label:String, options:List<VeilOption>, selected:String?,onSelect:(String)->Unit,
                        modifier:Modifier, enabled:Boolean,command:Boolean) {
    var expanded by remember { mutableStateOf(false) }
    val s=LocalVeil.current
    val option=options.firstOrNull{it.id==selected}
    val close={expanded=false}
    Box(modifier) {
        if(command)VeilButton(label,{expanded=true},kind=VeilKind.Secondary,enabled=enabled,icon="B041")
        else Column {
            Text(label,style=MaterialTheme.typography.labelMedium,color=s.colors.sub)
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth().heightIn(min=maxOf(48,s.size.field).dp).clip(RoundedCornerShape(s.size.fieldRadius.dp))
                .background(s.colors.fieldFill).border(1.dp,s.colors.edgeStrong,RoundedCornerShape(s.size.fieldRadius.dp))
                .clickable(enabled=enabled,role=Role.DropdownList){expanded=true}.padding(horizontal=14.dp,vertical=8.dp),
                horizontalArrangement=Arrangement.spacedBy(10.dp),verticalAlignment=Alignment.CenterVertically) {
                option?.icon?.let { VeilIcon(it) }
                Text(option?.label?:"请选择",Modifier.weight(1f),color=if(enabled)s.colors.ink else s.colors.disabled)
                VeilIcon(if(expanded)"B021" else "B022")
            }
        }
        if(expanded&&enabled){
            if(s.widthDp<768)ModalBottomSheet(onDismissRequest=close,containerColor=s.colors.base) {
                Text(label,Modifier.padding(18.dp),style=MaterialTheme.typography.titleMedium)
                Column(Modifier.verticalScroll(rememberScrollState()).padding(8.dp)){Options(options,selected,onSelect,close)}
            }else DropdownMenu(true,close,modifier=Modifier.widthIn(min=206.dp).heightIn(max=380.dp),containerColor=s.colors.base){
                Options(options,selected,onSelect,close)
            }
        }
    }
}
@Composable
fun VeilSelect(label:String,options:List<VeilOption>,value:String,onChange:(String)->Unit,modifier:Modifier=Modifier,enabled:Boolean=true) =
    MenuControl(label,options,value,onChange,modifier,enabled,false)
@Composable
fun VeilMenu(label:String,options:List<VeilOption>,onAction:(String)->Unit,modifier:Modifier=Modifier,enabled:Boolean=true) =
    MenuControl(label,options,null,onAction,modifier,enabled,true)
@Composable
fun VeilToolbar(options:List<VeilOption>,selected:String?,onAction:(String)->Unit,modifier:Modifier=Modifier) {
    VeilSurface(modifier,"tool",4.dp) {
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(3.dp)) {
            for(x in options) {
                if(x.icon!=null)VeilIconButton(x.icon,x.label,{onAction(x.id)},selected=selected?.let{it==x.id},enabled=x.enabled)
                else VeilButton(x.label,{onAction(x.id)},kind=if(x.id==selected)VeilKind.Primary else VeilKind.Text,enabled=x.enabled)
            }
        }
    }
}
@Composable
private fun ChoiceRow(options:List<VeilOption>,value:String,onChange:(String)->Unit,modifier:Modifier,kind:String) {
    val p=LocalVeil.current.colors
    Row(modifier.selectableGroup().horizontalScroll(rememberScrollState())
        .background(if(kind=="segment")p.line else Color.Transparent,RoundedCornerShape(16.dp)).padding(4.dp),
        horizontalArrangement=Arrangement.spacedBy(4.dp)) {
        for(x in options){
            val selected=x.id==value
            val active=p.link
            Column(Modifier.clip(RoundedCornerShape(12.dp))
                .background(if(kind=="segment"&&selected)p.raised else Color.Transparent)
                .selectable(selected,x.enabled,role=if(kind=="tab")Role.Tab else Role.RadioButton){onChange(x.id)}) {
                Row(Modifier.heightIn(min=48.dp).padding(horizontal=14.dp),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    if(kind=="radio")RadioButton(selected,null,enabled=x.enabled)
                    x.icon?.let{VeilIcon(it,size=18.dp)}
                    Text(x.label,color=when{!x.enabled->p.disabled;selected->active;else->p.sub},
                        style=MaterialTheme.typography.labelLarge)
                }
                if(kind=="tab")Box(Modifier.padding(start=14.dp).size(28.dp,3.dp).background(if(selected)active else Color.Transparent))
            }
        }
    }
}
@Composable
fun VeilTabs(options:List<VeilOption>,value:String,onChange:(String)->Unit,modifier:Modifier=Modifier) =
    ChoiceRow(options,value,onChange,modifier,"tab")
@Composable
fun VeilSegmented(options:List<VeilOption>,value:String,onChange:(String)->Unit,modifier:Modifier=Modifier) =
    ChoiceRow(options,value,onChange,modifier,"segment")
@Composable
fun VeilRadioGroup(options:List<VeilOption>,value:String,onChange:(String)->Unit,modifier:Modifier=Modifier) =
    ChoiceRow(options,value,onChange,modifier,"radio")
@Composable
fun VeilDisclosure(label:String,expanded:Boolean,onExpand:(Boolean)->Unit,modifier:Modifier=Modifier,content:@Composable ()->Unit) {
    Column(modifier) {
        Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable(role=Role.Button){onExpand(!expanded)}
            .semantics { stateDescription=if(expanded)"展开" else "折叠" },
            horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically) {
            VeilIcon(if(expanded)"B022" else "B020",size=18.dp);Text(label,style=MaterialTheme.typography.titleSmall)
        }
        if(expanded)content()
    }
}
data class VeilNode(val id:String,val label:String,val icon:String?=null,val children:List<VeilNode> = emptyList())
@Composable
fun VeilTree(nodes:List<VeilNode>,selected:String?,expanded:Set<String>,onSelect:(String)->Unit,
             onExpand:(Set<String>)->Unit,modifier:Modifier=Modifier) {
    val p=LocalVeil.current.colors
    Column(modifier){
        for(n in nodes){
            val opened=n.id in expanded
            Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clip(RoundedCornerShape(12.dp))
                .background(if(selected==n.id)p.solidSelect else Color.Transparent)
                .selectable(selected==n.id){onSelect(n.id)},verticalAlignment=Alignment.CenterVertically){
                if(n.children.isNotEmpty())VeilIconButton(if(opened)"B022" else "B020",if(opened)"折叠" else "展开",
                    {onExpand(if(opened)expanded-n.id else expanded+n.id)})
                else Spacer(Modifier.width(48.dp))
                VeilIcon(n.icon?:if(n.children.isEmpty())"B057" else "B055",size=20.dp)
                Spacer(Modifier.width(8.dp));Text(n.label,color=if(selected==n.id)p.link else p.ink)
            }
            if(opened&&n.children.isNotEmpty())VeilTree(n.children,selected,expanded,onSelect,onExpand,Modifier.padding(start=16.dp))
        }
    }
}
@Composable
fun VeilTable(columns:List<String>,rows:List<List<String>>,modifier:Modifier=Modifier,columnWidth:Dp=144.dp,
              onSort:((Int)->Unit)?=null, sort:Int?=null,ascending:Boolean=true) {
    val p=LocalVeil.current.colors
    Column(modifier.horizontalScroll(rememberScrollState())) {
        Row(Modifier.background(p.line)){
            columns.forEachIndexed{i,title->
                val action=if(onSort!=null)Modifier.clickable(role=Role.Button){onSort(i)}else Modifier
                Row(Modifier.width(columnWidth).heightIn(min=48.dp).then(action).padding(horizontal=8.dp),
                    verticalAlignment=Alignment.CenterVertically){
                    Text(title,Modifier.weight(1f),style=MaterialTheme.typography.labelLarge)
                    if(onSort!=null)VeilIcon(if(i!=sort)"B033" else if(ascending)"B021" else "B022",size=16.dp)
                }
            }
        }
        for(r in rows)Row{columns.indices.forEach{i->Text(r.getOrNull(i).orEmpty(),Modifier.width(columnWidth).padding(8.dp))}}
        if(rows.isEmpty())Text("暂无数据",Modifier.padding(12.dp))
    }
}
@Composable
fun VeilDialog(heading:String,message:String,onConfirm:()->Unit,onDismiss:()->Unit,confirm:String="确定",
               cancel:String="取消",danger:Boolean=false,loading:Boolean=false,content:@Composable ()->Unit={}) {
    Dialog(onDismiss,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        VeilSurface(Modifier.padding(18.dp).widthIn(max=440.dp).verticalScroll(rememberScrollState()),"sheet",22.dp){
            Text(heading,style=MaterialTheme.typography.titleLarge)
            Text(message,Modifier.padding(vertical=14.dp),color=LocalVeil.current.colors.sub)
            content()
            Spacer(Modifier.height(18.dp))
            VeilButton(confirm,onConfirm,Modifier.fillMaxWidth(),kind=if(danger)VeilKind.Danger else VeilKind.Primary,loading=loading)
            Spacer(Modifier.height(8.dp))
            VeilButton(cancel,onDismiss,Modifier.fillMaxWidth(),kind=VeilKind.Secondary)
        }
    }
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VeilSheet(heading:String,onDismiss:()->Unit,content:@Composable ColumnScope.()->Unit) {
    ModalBottomSheet(onDismissRequest=onDismiss,containerColor=LocalVeil.current.colors.base) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp)){
            Text(heading,style=MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(16.dp));content()
        }
    }
}
@Composable
private fun statusColor(kind:VeilStatus):Color {
    val p=LocalVeil.current.colors
    return when(kind){VeilStatus.Success->p.success;VeilStatus.Warning->p.warning;VeilStatus.Error->p.error;else->p.link}
}
@Composable
fun VeilBadge(label:String,modifier:Modifier=Modifier,kind:VeilStatus=VeilStatus.Info) {
    val c=statusColor(kind)
    Text(label,modifier.background(c.copy(alpha=.09f),RoundedCornerShape(50)).padding(horizontal=10.dp,vertical=4.dp),
        color=c,style=MaterialTheme.typography.labelMedium)
}
@Composable
fun VeilNotice(message:String,modifier:Modifier=Modifier,kind:VeilStatus=VeilStatus.Info) {
    val c=statusColor(kind)
    Row(modifier.fillMaxWidth().background(c.copy(alpha=.09f),RoundedCornerShape(14.dp)).padding(12.dp)
        .semantics { liveRegion=LiveRegionMode.Polite },verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
        VeilIcon(when(kind){VeilStatus.Success->"B137";VeilStatus.Warning->"B140";VeilStatus.Error->"B138";else->"B139"},tint=c,size=19.dp)
        Text(message,color=c,style=MaterialTheme.typography.bodyMedium)
    }
}
@Composable
fun VeilToast(message:String,onDismiss:()->Unit,modifier:Modifier=Modifier,kind:VeilStatus=VeilStatus.Info,durationMs:Long=2400L) {
    val dismiss by rememberUpdatedState(onDismiss)
    LaunchedEffect(message,kind,durationMs){if(durationMs>0){kotlinx.coroutines.delay(durationMs);dismiss()}}
    VeilSurface(modifier,"sheet",6.dp){VeilNotice(message,kind=kind)}
}
@Composable
fun VeilProgress(label:String,value:Float?,modifier:Modifier=Modifier) {
    Column(modifier,verticalArrangement=Arrangement.spacedBy(8.dp)){
        Text(label,style=MaterialTheme.typography.labelMedium)
        if(value==null)LinearProgressIndicator(Modifier.fillMaxWidth())
        else LinearProgressIndicator(progress={value.coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth())
    }
}
@Composable
fun VeilEmpty(label:String,description:String,modifier:Modifier=Modifier,icon:String="B004",content:@Composable ()->Unit={}) {
    Column(modifier.fillMaxWidth().padding(18.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(8.dp)){
        VeilIcon(icon,size=32.dp,tint=LocalVeil.current.colors.link)
        Text(label,style=MaterialTheme.typography.titleMedium);Text(description,color=LocalVeil.current.colors.sub)
        content()
    }
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VeilTooltip(label:String,content:@Composable ()->Unit) {
    TooltipBox(positionProvider=TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip={PlainTooltip { Text(label) }},state=rememberTooltipState(),content=content)
}
