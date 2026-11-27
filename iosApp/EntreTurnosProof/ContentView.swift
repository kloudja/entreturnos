import SwiftUI
import UIKit
import UniformTypeIdentifiers
import EntreTurnosProofKit

struct ContentView: View {
    var body: some View {
        ProofComposeContainer()
            .ignoresSafeArea(.all)
    }
}

private struct ProofComposeContainer: UIViewControllerRepresentable {
    func makeCoordinator() -> ProofHostCoordinator {
        ProofHostCoordinator()
    }

    func makeUIViewController(context: Context) -> UIViewController {
        let host = ProofHostViewController(coordinator: context.coordinator)
        context.coordinator.hostViewController = host
        return host
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}

private final class ProofHostViewController: UIViewController {
    private let coordinator: ProofHostCoordinator

    init(coordinator: ProofHostCoordinator) {
        self.coordinator = coordinator
        super.init(nibName: nil, bundle: nil)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        coordinator.seedSyntheticFileIfNeeded()
        let composeVC = coordinator.session.createViewController()
        addChild(composeVC)
        composeVC.view.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(composeVC.view)
        NSLayoutConstraint.activate([
            composeVC.view.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            composeVC.view.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            composeVC.view.topAnchor.constraint(equalTo: view.topAnchor),
            composeVC.view.bottomAnchor.constraint(equalTo: view.bottomAnchor),
        ])
        composeVC.didMove(toParent: self)
    }
}

private final class ProofHostCoordinator: NSObject, UIDocumentPickerDelegate {
    weak var hostViewController: UIViewController?
    private(set) lazy var session: IosProofHostSession = IosProofHostSession(
        onRequestPickFile: { [weak self] in
            DispatchQueue.main.async {
                self?.presentDocumentPicker()
            }
        },
        onRequestLoadSynthetic: { [weak self] in
            DispatchQueue.main.async {
                self?.loadSeededSyntheticFile()
            }
        },
        resetStorageOnLaunch: CommandLine.arguments.contains("--reset-proof-storage")
    )

    private var syntheticDocumentsURL: URL {
        let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first!
        return docs.appendingPathComponent(SyntheticKmpFixture.shared.FILE_NAME)
    }

    func seedSyntheticFileIfNeeded() {
        let destination = syntheticDocumentsURL
        if FileManager.default.fileExists(atPath: destination.path) {
            return
        }
        if let bundleURL = Bundle.main.url(forResource: "escala-sintetica-kmp01", withExtension: "xlsx") {
            try? FileManager.default.copyItem(at: bundleURL, to: destination)
        }
    }

    private func loadSeededSyntheticFile() {
        seedSyntheticFileIfNeeded()
        let targetURL: URL? = FileManager.default.fileExists(atPath: syntheticDocumentsURL.path)
            ? syntheticDocumentsURL
            : Bundle.main.url(forResource: "escala-sintetica-kmp01", withExtension: "xlsx")
        guard let url = targetURL else {
            session.reportPickerError(message: "Ficheiro sintético não encontrado no bundle iOS.")
            return
        }
        do {
            let data = try Data(contentsOf: url)
            session.deliverPickedFile(fileName: url.lastPathComponent, data: data)
        } catch {
            session.reportPickerError(message: "Erro ao ler ficheiro sintético: \(error.localizedDescription)")
        }
    }

    private func presentDocumentPicker() {
        guard let presenter = hostViewController else { return }
        var types: [UTType] = [.data]
        if let xlsx = UTType(filenameExtension: "xlsx") {
            types.insert(xlsx, at: 0)
        }
        let picker = UIDocumentPickerViewController(forOpeningContentTypes: types, asCopy: true)
        picker.delegate = self
        picker.allowsMultipleSelection = false
        presenter.present(picker, animated: true)
    }

    func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
        guard let url = urls.first else { return }
        let accessed = url.startAccessingSecurityScopedResource()
        defer {
            if accessed {
                url.stopAccessingSecurityScopedResource()
            }
        }
        do {
            let data = try Data(contentsOf: url)
            session.deliverPickedFile(fileName: url.lastPathComponent, data: data)
        } catch {
            session.reportPickerError(message: "Erro ao abrir o ficheiro selecionado: \(error.localizedDescription)")
        }
    }
}
