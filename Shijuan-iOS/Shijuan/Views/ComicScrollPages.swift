import SwiftUI
import UIKit

/// One continuous strip. Only visible cells retain decoded pages; measured heights survive reuse.
struct ComicScrollPages: UIViewRepresentable {
    let pages: ComicPageList
    let jm: Bool
    @AppStorage("comic.reader.zoom") private var zoom = true
    init(pages: ComicPageList, jm: Bool, page: Binding<Int>, toggleControls: @escaping () -> Void) {
        self.pages = pages; self.jm = jm; _page = page; self.toggleControls = toggleControls
    }
    @Binding var page: Int
    let toggleControls: () -> Void

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIView(context: Context) -> UITableView {
        let table = ComicStripTable(frame: .zero, style: .plain)
        table.backgroundColor = .black
        table.separatorStyle = .none
        table.contentInsetAdjustmentBehavior = .never
        table.allowsSelection = false
        table.estimatedRowHeight = 0
        table.register(ComicStripCell.self, forCellReuseIdentifier: "page")
        let coordinator = context.coordinator
        table.dataSource = coordinator; table.delegate = coordinator
        table.onWidthChanged = { [weak table, weak coordinator] in
            guard let table else { return }
            coordinator?.resize(table)
        }
        let tap = UITapGestureRecognizer(target: coordinator, action: #selector(Coordinator.tapped))
        tap.delegate = coordinator
        table.addGestureRecognizer(tap)
        return table
    }

    func updateUIView(_ table: UITableView, context: Context) {
        let coordinator = context.coordinator
        coordinator.parent = self
        if page != coordinator.current { coordinator.jump(to: page, in: table) }
    }

    final class Coordinator: NSObject, UITableViewDataSource, UITableViewDelegate, UIGestureRecognizerDelegate {
        var parent: ComicScrollPages
        var current: Int
        private var ratios: [Int: CGFloat] = [:]
        private var adjusting = false

        init(_ parent: ComicScrollPages) { self.parent = parent; current = parent.page }

        func resize(_ table: UITableView) {
            adjusting = true
            table.reloadData()
            jump(to: current, in: table)
            adjusting = false
        }

        func jump(to row: Int, in table: UITableView) {
            current = row
            guard table.bounds.width > 0, table.bounds.height > 0, table.numberOfRows(inSection: 0) > row else { return }
            table.scrollToRow(at: IndexPath(row: row, section: 0), at: .top, animated: false)
        }

        func tableView(_ table: UITableView, numberOfRowsInSection section: Int) -> Int { parent.pages.images.count }

        func tableView(_ table: UITableView, heightForRowAt indexPath: IndexPath) -> CGFloat {
            max(1, ceil(table.bounds.width * (ratios[indexPath.row] ?? 1.4)))
        }

        func tableView(_ table: UITableView, cellForRowAt indexPath: IndexPath) -> UITableViewCell {
            table.dequeueReusableCell(withIdentifier: "page", for: indexPath)
        }

        func tableView(_ table: UITableView, willDisplay cell: UITableViewCell, forRowAt indexPath: IndexPath) {
            guard let cell = cell as? ComicStripCell else { return }
            let row = indexPath.row
            cell.artwork.zoomEnabled = parent.zoom
            let url = parent.pages.images[row], referer = parent.pages.referer, jm = parent.jm
            cell.load(row: row, url: url, referer: referer, jm: jm) { [weak self, weak table] ratio in
                guard let self, let table, self.ratios[row] != ratio else { return }
                // Changing an earlier row's estimated height must not move the page under the finger.
                let anchor = self.topRow(table)
                let before = anchor.map { table.rectForRow(at: $0).minY } ?? 0
                let offset = table.contentOffset.y
                self.ratios[row] = ratio
                self.adjusting = true
                UIView.performWithoutAnimation {
                    table.beginUpdates(); table.endUpdates()
                    if let anchor, row < anchor.row {
                        let delta = table.rectForRow(at: anchor).minY - before
                        table.contentOffset.y = offset + delta
                    }
                }
                self.adjusting = false
            }
        }

        func tableView(_ table: UITableView, didEndDisplaying cell: UITableViewCell, forRowAt indexPath: IndexPath) {
            (cell as? ComicStripCell)?.releasePage(row: indexPath.row)
        }

        private func topRow(_ table: UITableView) -> IndexPath? {
            table.indexPathForRow(at: CGPoint(x: table.bounds.midX, y: max(0, table.contentOffset.y) + 1))
        }

        func scrollViewDidScroll(_ scrollView: UIScrollView) {
            guard !adjusting, scrollView.isDragging || scrollView.isDecelerating,
                  let table = scrollView as? UITableView, let first = topRow(table) else { return }
            let atEnd = table.contentOffset.y > 0 && table.contentOffset.y + table.bounds.height >= table.contentSize.height - 1
            let row = atEnd ? parent.pages.images.count - 1 : first.row
            if current != row { current = row; parent.page = row }
        }

        @objc func tapped() { parent.toggleControls() }
        func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldRequireFailureOf otherGestureRecognizer: UIGestureRecognizer) -> Bool {
            (otherGestureRecognizer as? UITapGestureRecognizer)?.numberOfTapsRequired == 2
        }
        func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
            var view = touch.view
            while let next = view { if next is UIControl { return false }; view = next.superview }
            return true
        }
    }
}

private final class ComicStripTable: UITableView {
    var onWidthChanged: (() -> Void)?
    private var width: CGFloat = 0
    override func layoutSubviews() {
        super.layoutSubviews()
        if bounds.width > 0, bounds.height > 0, width != bounds.width {
            width = bounds.width
            DispatchQueue.main.async { [weak self] in self?.onWidthChanged?() }
        }
    }
}

private final class ComicStripCell: UITableViewCell {
    let artwork = ComicZoomImage()
    private let spinner = UIActivityIndicatorView(style: .medium)
    private let retry = UIButton(type: .system)
    private var task: Task<Void, Never>?
    private var reload: (() -> Void)?
    private var row: Int?

    override init(style: UITableViewCell.CellStyle, reuseIdentifier: String?) {
        super.init(style: style, reuseIdentifier: reuseIdentifier)
        backgroundColor = .black
        artwork.frame = contentView.bounds; artwork.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        contentView.addSubview(artwork)
        spinner.color = .white
        retry.setTitle("重新加载本页", for: .normal)
        retry.addTarget(self, action: #selector(retryPage), for: .touchUpInside)
        for view in [spinner as UIView, retry] {
            view.translatesAutoresizingMaskIntoConstraints = false
            contentView.addSubview(view)
            NSLayoutConstraint.activate([view.centerXAnchor.constraint(equalTo: contentView.centerXAnchor), view.centerYAnchor.constraint(equalTo: contentView.centerYAnchor)])
        }
    }
    required init?(coder: NSCoder) { fatalError("init(coder:) is unsupported") }

    func load(row: Int, url: URL, referer: URL, jm: Bool, measured: @escaping (CGFloat) -> Void) {
        task?.cancel(); artwork.image = nil; self.row = row
        accessibilityLabel = "第 \(row + 1) 页"
        reload = { [weak self] in
            guard let self else { return }
            self.retry.isHidden = true; self.spinner.startAnimating()
            self.task = Task { [weak self] in
                do {
                    let image = try await ComicArtwork.load(url, referer: referer, jm: jm)
                    try Task.checkCancellation()
                    guard let self, self.row == row else { return }
                    self.artwork.image = image; self.spinner.stopAnimating()
                    measured(image.size.height / max(1, image.size.width))
                } catch {
                    guard !Task.isCancelled, let self, self.row == row else { return }
                    self.spinner.stopAnimating(); self.retry.isHidden = false
                }
            }
        }
        reload?()
    }
    @objc private func retryPage() { reload?() }
    func releasePage(row: Int) {
        guard self.row == row else { return }
        task?.cancel(); task = nil; reload = nil; artwork.image = nil; self.row = nil
    }
}

final class ComicZoomImage: UIScrollView, UIScrollViewDelegate {
    private let picture = UIImageView()
    private var lastSize = CGSize.zero
    var fillWidth = false
    var zoomEnabled = true { didSet { maximumZoomScale = zoomEnabled ? 4 : 1; if !zoomEnabled { setZoomScale(1, animated: false) } } }
    var image: UIImage? {
        get { picture.image }
        set { if picture.image !== newValue { picture.image = newValue; lastSize = .zero; setZoomScale(1, animated: false); setNeedsLayout() } }
    }
    override init(frame: CGRect) {
        super.init(frame: frame); delegate = self; maximumZoomScale = 4; bounces = false; contentInsetAdjustmentBehavior = .never
        picture.contentMode = .scaleAspectFit; addSubview(picture)
        let tap = UITapGestureRecognizer(target: self, action: #selector(doubleTap(_:))); tap.numberOfTapsRequired = 2; addGestureRecognizer(tap)
    }
    required init?(coder: NSCoder) { fatalError() }
    override func layoutSubviews() {
        super.layoutSubviews()
        if bounds.size != lastSize {
            lastSize = bounds.size; setZoomScale(1, animated: false)
            let height = fillWidth ? max(bounds.height, bounds.width * (image?.size.height ?? 1) / max(1, image?.size.width ?? 1)) : bounds.height
            picture.frame = CGRect(x: 0, y: 0, width: bounds.width, height: height); contentSize = picture.bounds.size
            scrollViewDidZoom(self)
        }
    }
    func viewForZooming(in scrollView: UIScrollView) -> UIView? { picture }
    func scrollViewDidZoom(_ scrollView: UIScrollView) { panGestureRecognizer.isEnabled = zoomScale > 1 || contentSize.height > bounds.height + 1 }
    @objc private func doubleTap(_ tap: UITapGestureRecognizer) {
        guard zoomEnabled else { return }
        if zoomScale > 1 { setZoomScale(1, animated: true); return }
        let p = tap.location(in: picture), w = bounds.width / 2, h = bounds.height / 2
        zoom(to: CGRect(x: p.x - w / 2, y: p.y - h / 2, width: w, height: h), animated: true)
    }
}
