package veil.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

data class VeilStyle(val product:String,val dark:Boolean,val widthDp:Int,val solid:Boolean) {
    val colors = veilColors(product,dark)
    val size = veilSize(widthDp)
    val target = maxOf(48,size.target).dp
}
val LocalVeil = staticCompositionLocalOf { VeilStyle("forge",false,412,false) }

@Composable
fun VeilTheme(product:String, dark:Boolean, widthDp:Int, solid:Boolean=false, content:@Composable ()->Unit) {
    val style = remember(product,dark,widthDp,solid) { VeilStyle(product,dark,widthDp,solid) }
    CompositionLocalProvider(LocalVeil provides style) {
        MaterialTheme(colorScheme=veilScheme(product,dark), typography=MaterialTheme.typography, shapes=MaterialTheme.shapes) {
            CompositionLocalProvider(LocalContentColor provides style.colors.ink, content=content)
        }
    }
}

@Composable
fun VeilSurface(modifier:Modifier=Modifier, layer:String="body", padding:Dp=16.dp,
                content:@Composable ColumnScope.()->Unit) {
    val s=LocalVeil.current
    Column(modifier.veilSurface(s.product,s.dark,layer,s.solid).padding(padding),content=content)
}

@Composable
fun VeilIcon(id:String, modifier:Modifier=Modifier, description:String?=null,
             size:Dp=LocalVeil.current.size.icon.dp, tint:Color=LocalContentColor.current) {
    val paths=remember(id) { strokes(id).map { it to PathParser().parsePathString(it.d).toPath() } }
    val style=remember { Stroke(1.72f,cap=StrokeCap.Round,join=StrokeJoin.Round) }
    val dashed=remember { Stroke(1.72f,cap=StrokeCap.Round,join=StrokeJoin.Round,
        pathEffect=PathEffect.dashPathEffect(floatArrayOf(2.45f,2.8f))) }
    val semantics=if (description!=null) Modifier.semantics { contentDescription=description } else Modifier
    Canvas(modifier.size(size).then(semantics)) {
        val unit=this.size.minDimension/24f
        translate(center.x-12*unit,center.y-12*unit) {
            scale(unit,unit,androidx.compose.ui.geometry.Offset.Zero) {
                paths.forEach { (item,path) ->
                    rotate(item.rotation,androidx.compose.ui.geometry.Offset(12f,12f)) {
                        if(item.filled)drawPath(path,tint,alpha=item.opacity)
                        if(item.stroke)drawPath(path,tint,alpha=item.opacity,style=if(item.dash)dashed else style)
                    }
                }
            }
        }
    }
}

enum class VeilKind { Primary, Secondary, Tint, Text, Danger }
enum class VeilStatus { Info, Success, Warning, Error }
data class VeilOption(val id:String,val label:String,val icon:String?=null,val enabled:Boolean=true)

@Composable
private fun actionBrush():Brush {
    val s=LocalVeil.current
    return remember(s){Brush.linearGradient(*veilStops(s.product,s.dark,"label").toTypedArray())}
}
@Composable
fun VeilButton(label:String,onClick:()->Unit,modifier:Modifier=Modifier,kind:VeilKind=VeilKind.Primary,
               icon:String?=null,enabled:Boolean=true,loading:Boolean=false,success:Boolean=false) {
    val s=LocalVeil.current
    val p=s.colors
    val fg=when{
        !enabled->p.disabled
        success->p.success
        kind==VeilKind.Primary||kind==VeilKind.Danger->p.onAction
        kind==VeilKind.Secondary->p.ink
        else->p.link
    }
    val bg=when {
        !enabled||success->p.panel
        kind==VeilKind.Danger->p.danger
        kind==VeilKind.Secondary->p.fieldFill
        kind==VeilKind.Tint->p.solidSelect
        else->Color.Transparent
    }
    val shape=RoundedCornerShape(s.size.radius.dp)
    val surface=if(enabled&&!success&&kind==VeilKind.Primary)Modifier.background(actionBrush()) else Modifier.background(bg)
    val edge=if(kind==VeilKind.Secondary)Modifier.border(1.dp,p.edge,shape) else Modifier
    Row(modifier.heightIn(min=maxOf(48,s.size.button).dp).clip(shape).then(surface).then(edge)
        .clickable(enabled=enabled&&!loading,role=Role.Button,onClick=onClick)
        .semantics { if(loading) stateDescription="处理中" }.padding(horizontal=16.dp,vertical=8.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp,Alignment.CenterHorizontally)) {
        if(icon!=null||success) {
            if(loading)CircularProgressIndicator(Modifier.size(18.dp),color=fg,strokeWidth=2.dp)
            else VeilIcon(if(success)"B040" else icon!!,tint=fg,size=18.dp)
        }
        Box(contentAlignment=Alignment.Center) {
            Text(label,color=if(loading&&icon==null&&!success)Color.Transparent else fg,style=MaterialTheme.typography.labelLarge)
            if(loading&&icon==null&&!success)CircularProgressIndicator(Modifier.size(16.dp),color=fg,strokeWidth=2.dp)
        }
    }
}

@Composable
fun VeilIconButton(icon:String,label:String,onClick:()->Unit,modifier:Modifier=Modifier,selected:Boolean?=null,enabled:Boolean=true) {
    val s=LocalVeil.current
    val fill=if(selected==true&&enabled)Modifier.background(actionBrush())else Modifier
    Box(modifier.sizeIn(minWidth=s.target,minHeight=s.target).clip(RoundedCornerShape(14.dp)).then(fill)
        .semantics { contentDescription=label; if(selected!=null)this.selected=selected }
        .clickable(enabled=enabled,role=Role.Button,onClick=onClick),contentAlignment=Alignment.Center) {
        VeilIcon(icon,tint=when{!enabled->s.colors.disabled;selected==true->s.colors.onAction;else->s.colors.ink})
    }
}

@Composable
fun VeilField(value:String,onValueChange:(String)->Unit,label:String,modifier:Modifier=Modifier,
              placeholder:String="",error:String?=null,hint:String?=null,readOnly:Boolean=false,
              enabled:Boolean=true,multiline:Boolean=false,leadingIcon:String?=null,clearable:Boolean=false,
              keyboardType:KeyboardType=KeyboardType.Text) {
    val s=LocalVeil.current
    val p=s.colors
    val note=error?:hint
    Column(modifier) {
        if(label.isNotBlank())Text(label,style=MaterialTheme.typography.labelMedium,color=p.sub,modifier=Modifier.padding(bottom=6.dp))
        OutlinedTextField(value,onValueChange,
            modifier=Modifier.fillMaxWidth().heightIn(min=maxOf(48,s.size.field).dp).semantics {
                contentDescription=label
                if(error!=null)this.error(error)
            }, readOnly=readOnly,enabled=enabled,singleLine=!multiline,minLines=if(multiline)3 else 1,
            shape=RoundedCornerShape(s.size.fieldRadius.dp),isError=error!=null,
            placeholder={Text(placeholder,color=p.dim)},keyboardOptions=KeyboardOptions(keyboardType=keyboardType),
            leadingIcon=if(leadingIcon!=null){{VeilIcon(leadingIcon,tint=p.sub)}}else null,
            trailingIcon=if(clearable&&enabled&&!readOnly&&value.isNotEmpty()){{VeilIconButton("B039","清空",{onValueChange("")})}}else null,
            colors=OutlinedTextFieldDefaults.colors(unfocusedContainerColor=p.fieldFill,focusedContainerColor=p.fieldFill,
                focusedBorderColor=p.focus,unfocusedBorderColor=p.edgeStrong,errorBorderColor=p.error,cursorColor=p.focus))
        if(note!=null)Text(note,color=if(error!=null)p.error else p.sub,style=MaterialTheme.typography.bodySmall,
            modifier=Modifier.padding(top=5.dp).semantics { liveRegion=LiveRegionMode.Polite })
    }
}
@Composable
fun VeilSearch(value:String,onValueChange:(String)->Unit,label:String,modifier:Modifier=Modifier) =
    VeilField(value,onValueChange,label,modifier,leadingIcon="B006",clearable=true)
@Composable
fun VeilTextarea(value:String,onValueChange:(String)->Unit,label:String,modifier:Modifier=Modifier) =
    VeilField(value,onValueChange,label,modifier,multiline=true)
@Composable
fun VeilSwitch(label:String,checked:Boolean,onChange:(Boolean)->Unit,modifier:Modifier=Modifier,enabled:Boolean=true) {
    Row(modifier.heightIn(min=48.dp).clickable(enabled=enabled,role=Role.Switch){onChange(!checked)}
        .semantics { toggleableState=androidx.compose.ui.state.ToggleableState(checked) },
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
        Switch(checked,null,enabled=enabled);Text(label)
    }
}
@Composable
fun VeilCheck(label:String,checked:Boolean,onChange:(Boolean)->Unit,modifier:Modifier=Modifier,enabled:Boolean=true) {
    Row(modifier.heightIn(min=48.dp).clickable(enabled=enabled,role=Role.Checkbox){onChange(!checked)}
        .semantics { toggleableState=androidx.compose.ui.state.ToggleableState(checked) },
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
        Checkbox(checked,null,enabled=enabled);Text(label)
    }
}
@Composable
fun VeilSlider(label:String,value:Float,onChange:(Float)->Unit,modifier:Modifier=Modifier,range:ClosedFloatingPointRange<Float> = 0f..1f,
               valueText:String=value.toString(),enabled:Boolean=true) {
    Column(modifier) {
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            Text(label,style=MaterialTheme.typography.labelLarge);Text(valueText,style=MaterialTheme.typography.labelLarge)
        }
        Slider(value,onChange,Modifier.semantics { contentDescription=label;stateDescription=valueText },valueRange=range,enabled=enabled)
    }
}
@Composable
fun VeilStepper(label:String,value:Int,onChange:(Int)->Unit,modifier:Modifier=Modifier,range:IntRange=0..100,step:Int=1) {
    require(step>0 && !range.isEmpty())
    Row(modifier,verticalAlignment=Alignment.CenterVertically) {
        Text(label,Modifier.weight(1f))
        VeilIconButton("B038","减少$label",{onChange((value.toLong()-step).coerceAtLeast(range.first.toLong()).toInt())},enabled=value>range.first)
        Text(value.toString())
        VeilIconButton("B037","增加$label",{onChange((value.toLong()+step).coerceAtMost(range.last.toLong()).toInt())},enabled=value<range.last)
    }
}
