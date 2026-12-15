//go:build windows

// NodeTern-Relay runs beside the desktop app. It only reads the desktop
// ledger and known public host keys, and writes its own per-user DPAPI state.
package main

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"net/http"
	"net/url"
	"os"
	"os/signal"
	"path/filepath"
	"strings"
	"time"

	"github.com/CrxzyChen/serverloom/mobilecore/internal/relay"
	"github.com/CrxzyChen/serverloom/mobilecore/internal/relaywire"
	"golang.org/x/term"
)

func main() {
	if err := run(); err != nil {
		fmt.Fprintln(os.Stderr, err)
		if len(os.Args) == 1 && term.IsTerminal(int(os.Stdin.Fd())) {
			fmt.Print("按回车退出 ")
			_, _ = bufio.NewReader(os.Stdin).ReadString('\n')
		}
		os.Exit(1)
	}
}

var console = bufio.NewReader(os.Stdin)

func prompt(label string) string {
	fmt.Print(label + " ")
	line, _ := console.ReadString('\n')
	return strings.TrimSpace(line)
}
func ask(path string) (relaywire.Pair, error) {
	var empty relaywire.Pair
	if path == "" {
		path = strings.Trim(prompt("将手机导出的 .slpair 文件拖到窗口，按回车"), "\"")
	}
	if !strings.EqualFold(filepath.Ext(path), ".slpair") {
		return empty, errors.New("请选择 .slpair 文件")
	}
	b, err := relay.ReadFile(path, 192<<10)
	if err != nil {
		return empty, errors.New("无法读取配对文件")
	}
	fmt.Print("输入手机配对口令（不回显） ")
	pass, err := term.ReadPassword(int(os.Stdin.Fd()))
	fmt.Println()
	if err != nil {
		return empty, errors.New("请在当前账户的交互终端输入口令")
	}
	defer clear(pass)
	p, err := relaywire.OpenTicket(b, string(pass), time.Now().Unix())
	if err != nil {
		return empty, err
	}
	for _, endpoint := range []string{p.Base, p.Push.URL} {
		if endpoint != "" {
			u, _ := url.Parse(endpoint)
			fmt.Printf("接收服务  %s://%s\n", u.Scheme, u.Host)
		}
	}
	fmt.Printf("所选目标  %d 台    设备核对码  %s\n", len(p.Hosts), p.Fingerprint())
	fmt.Println("核对接收服务和手机上的完整代码。继续将向上述服务发送加密的巡检事件和心跳，替换本机原配对。")
	check := prompt("输入手机核对码的最后六位确认，直接回车取消")
	fp := p.Fingerprint()
	if !strings.EqualFold(check, fp[len(fp)-6:]) {
		return empty, errors.New("已取消，未更改配对")
	}
	return p, nil
}

func run() error {
	config, err := os.UserConfigDir()
	if err != nil {
		return errors.New("无法定位桌面版用户目录")
	}
	local, err := os.UserCacheDir()
	if err != nil {
		return errors.New("无法定位本地用户目录")
	}
	path := flag.String("pair", "", "选择手机端导出的 .slpair 文件，会替换当前手机配对")
	forget := flag.Bool("forget", false, "撤销当前手机及待发队列，并使正在运行的转发器退出")
	status := flag.Bool("status", false, "仅查看本机状态，不读取桌面台账或联网")
	once := flag.Bool("once", false, "只同步一批消息并退出")
	ledger := flag.String("store", filepath.Join(config, "serverloom", "servers.json"), "桌面版台账的绝对路径（只读）")
	flag.Parse()
	if flag.NArg() == 1 && *path == "" {
		*path = flag.Arg(0)
	} else if flag.NArg() != 0 {
		return errors.New("请使用 -help 查看可用参数")
	}
	if (*forget || *status) && (*path != "" || *once) || *forget && *status {
		return errors.New("请单独使用 -forget 或 -status")
	}
	fmt.Println("NodeTern 巡燕 · Android 告警转发器  0.1.0-beta.2")
	d := storage{dir: filepath.Join(local, "ServerLoom-Relay")}
	var old relay.State
	err = d.locked(func() error {
		var e error
		old, e = d.load()
		if e != nil {
			return e
		}
		if *forget {
			old.Forget()
			if e = d.save(old); e != nil {
				return e
			}
			fmt.Println("已停止向这台手机发送事件。请同时在手机端解除配对。")
		} else if *status {
			if !old.Active() {
				fmt.Println("未配对")
				return nil
			}
			fmt.Printf("设备核对码  %s   目标 %d 台   待投递 %d 条\n", old.Pair.Fingerprint(), len(old.Pins), old.Pending())
		}
		return nil
	})
	if err != nil || *status || *forget {
		return err
	}
	if !filepath.IsAbs(*ledger) {
		return errors.New("请提供台账的绝对路径")
	}
	if !old.Active() || *path != "" {
		p, e := ask(*path)
		if e != nil {
			return e
		}
		if e = d.locked(func() error {
			s, err := d.load()
			if err != nil {
				return err
			}
			if s.Pair.ID != old.Pair.ID {
				return errors.New("配对已变化，请重新操作")
			}
			l, err := relay.ReadLedger(*ledger)
			if err != nil {
				return err
			}
			if err = s.PairWith(l, p, time.Now().Unix()); err != nil {
				return err
			}
			if err = d.save(s); err != nil {
				return err
			}
			old = s
			return nil
		}); e != nil {
			return e
		}
	}
	fmt.Printf("设备核对码  %s   目标 %d 台\n", old.Pair.Fingerprint(), len(old.Pins))
	fmt.Println("保持本窗口及桌面版运行。Ctrl+C 停止，另开窗口运行 NodeTern-Relay.exe -forget 可撤销配对。")
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt)
	defer stop()
	client := relay.HTTPClient()
	defer client.CloseIdleConnections()
	last := ""
	for ctx.Err() == nil {
		note, done, e := tick(ctx, d, *ledger, old.Pair.ID, client)
		if done {
			return e
		}
		if e != nil {
			note = e.Error()
		}
		if note != last {
			fmt.Println(time.Now().Format("15:04:05"), note)
			last = note
		}
		if *once {
			return e
		}
		select {
		case <-ctx.Done():
			return nil
		case <-time.After(10 * time.Second):
		}
	}
	return nil
}

func tick(ctx context.Context, d storage, path, id string, client *http.Client) (note string, done bool, err error) {
	err = d.locked(func() error {
		s, e := d.load()
		if e != nil {
			return e
		}
		if !s.Active() || s.Pair.ID != id {
			done = true
			return errors.New("本机配对已撤销或已更换，停止转发")
		}
		l, e := relay.ReadLedger(path)
		if e != nil {
			return e
		}
		now := time.Now().Unix()
		previous, _ := json.Marshal(s)
		defer clear(previous)
		s.Update(l, now, desktopRunning())
		queued, _ := json.Marshal(s)
		defer clear(queued)
		if !bytes.Equal(previous, queued) {
			if e = d.save(s); e != nil {
				return e
			}
		}
		delivery := s.Deliver(ctx, client, now)
		after, _ := json.Marshal(s)
		defer clear(after)
		if !bytes.Equal(queued, after) {
			if e = d.save(s); e != nil {
				return e
			}
		}
		labels := map[string]string{"idle": "没有已启用且允许桌面通知的计划", "paused": "调度已暂停", "partial": "部分目标未启用巡检通知", "online": "桌面巡检在线", "offline": "未检测到桌面版进程", "stale": "计划未按时更新", "changed": "部分连接或指纹已更改，请重新配对"}
		note = fmt.Sprintf("%s · 未恢复 %d · 待投递 %d", labels[s.Source], s.Open, s.Pending())
		if s.Gap > 0 {
			note += " · 曾出现台账断档，请在桌面核对历史"
		}
		if s.Push.Retry > now || s.Poll.Retry > now {
			note += " · 等待重试"
		}
		return delivery
	})
	return
}
