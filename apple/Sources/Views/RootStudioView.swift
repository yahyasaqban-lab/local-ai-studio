import SwiftUI

enum AppleDestination: Hashable {
    case workbench
    case models
    case uta
}

struct RootStudioView: View {
    @ObservedObject var viewModel: StudioViewModel
    #if os(iOS)
    @Environment(\.horizontalSizeClass) private var sizeClass
    #endif

    @State private var selectedTab: AppleDestination = .workbench
    @State private var showInspector = true
    @State private var showSettingsSheet = false
    @State private var showSessionsSheet = false

    var body: some View {
        ZStack(alignment: .top) {
            #if os(iOS)
            if sizeClass == .compact {
                iPhoneLayout
            } else {
                splitViewLayout
            }
            #else
            splitViewLayout
            #endif

            if let notice = viewModel.noticeBanner {
                Text(notice)
                    .font(.caption.bold())
                    .padding(.horizontal, 14)
                    .padding(.vertical, 8)
                    .background(.thinMaterial)
                    .clipShape(Capsule())
                    .shadow(radius: 6)
                    .padding(.top, 12)
                    .transition(.move(edge: .top).combined(with: .opacity))
            }
        }
        .animation(.easeInOut(duration: 0.2), value: viewModel.noticeBanner)
    }

    // iPad & macOS 3-Pane AI Studio Layout (Sidebar + Workbench/Models + Right Inspector)
    private var splitViewLayout: some View {
        NavigationSplitView {
            List {
                Section("Workspace") {
                    Button {
                        selectedTab = .workbench
                    } label: {
                        Label("Workbench", systemImage: "sparkles")
                    }
                    Button {
                        selectedTab = .models
                    } label: {
                        Label("Models (\(viewModel.installedModels.count))", systemImage: "cpu")
                    }
                    Button {
                        selectedTab = .uta
                    } label: {
                        Label("Agents Hub (UTA + Hayula)", systemImage: "network")
                    }
                }

                Section("Prompt Library") {
                    Button {
                        viewModel.createNewSession()
                        selectedTab = .workbench
                    } label: {
                        Label("New Prompt", systemImage: "plus.circle.fill")
                    }
                    ForEach(viewModel.sessions) { session in
                        HStack {
                            Button(session.title) {
                                viewModel.selectSession(session.id)
                                selectedTab = .workbench
                            }
                            .lineLimit(1)
                            Spacer()
                            Button(role: .destructive) {
                                viewModel.deleteSession(session.id)
                            } label: {
                                Image(systemName: "trash").font(.caption)
                            }
                            .buttonStyle(.borderless)
                        }
                    }
                }
            }
            .navigationTitle("Local AI Studio")
        } detail: {
            Group {
                if selectedTab == .workbench {
                    WorkbenchView(
                        viewModel: viewModel,
                        onOpenModels: { selectedTab = .models },
                        onToggleSettings: { showInspector.toggle() }
                    )
                    .inspector(isPresented: $showInspector) {
                        RunSettingsView(viewModel: viewModel, onDismiss: nil)
                            .inspectorColumnWidth(min: 280, ideal: 310, max: 380)
                    }
                } else if selectedTab == .uta {
                    UtaIntegrationView(viewModel: viewModel, onOpenWorkbench: { selectedTab = .workbench })
                } else {
                    ModelsLibraryView(viewModel: viewModel)
                }
            }
            .navigationTitle(selectedTab == .workbench ? (viewModel.activeSession?.title ?? "Workbench") : (selectedTab == .uta ? "Agents Hub" : "Model Library"))
        }
    }

    // iPhone Compact Layout (Bottom Tabs + Sheets for History & Run Settings)
    #if os(iOS)
    private var iPhoneLayout: some View {
        TabView(selection: $selectedTab) {
            NavigationStack {
                WorkbenchView(
                    viewModel: viewModel,
                    onOpenModels: { selectedTab = .models },
                    onToggleSettings: { showSettingsSheet = true }
                )
                .navigationTitle(viewModel.activeSession?.title ?? "Workbench")
                .toolbar {
                    ToolbarItem(placement: .topBarLeading) {
                        Button {
                            showSessionsSheet = true
                        } label: {
                            Image(systemName: "sidebar.left")
                        }
                    }
                    ToolbarItem(placement: .topBarTrailing) {
                        Button {
                            showSettingsSheet = true
                        } label: {
                            Image(systemName: "slider.horizontal.3")
                        }
                    }
                }
            }
            .tabItem {
                Label("Workbench", systemImage: "sparkles")
            }
            .tag(AppleDestination.workbench)

            NavigationStack {
                ModelsLibraryView(viewModel: viewModel)
            }
            .tabItem {
                Label("Models", systemImage: "cpu")
            }
            .tag(AppleDestination.models)

            NavigationStack {
                UtaIntegrationView(viewModel: viewModel, onOpenWorkbench: { selectedTab = .workbench })
                    .navigationTitle("Agents")
            }
            .tabItem {
                Label("Agents", systemImage: "network")
            }
            .tag(AppleDestination.uta)
        }
        .sheet(isPresented: $showSettingsSheet) {
            NavigationStack {
                RunSettingsView(viewModel: viewModel, onDismiss: { showSettingsSheet = false })
            }
        }
        .sheet(isPresented: $showSessionsSheet) {
            NavigationStack {
                List {
                    Button {
                        viewModel.createNewSession()
                        showSessionsSheet = false
                    } label: {
                        Label("New Prompt", systemImage: "plus.circle.fill")
                    }
                    ForEach(viewModel.sessions) { session in
                        Button(session.title) {
                            viewModel.selectSession(session.id)
                            showSessionsSheet = false
                        }
                    }
                    .onDelete { offsets in
                        for idx in offsets {
                            viewModel.deleteSession(viewModel.sessions[idx].id)
                        }
                    }
                }
                .navigationTitle("Prompt Library")
                .toolbar {
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Done") { showSessionsSheet = false }
                    }
                }
            }
        }
    }
    #endif
}
